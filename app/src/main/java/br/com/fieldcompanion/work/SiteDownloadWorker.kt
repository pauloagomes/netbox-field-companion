package br.com.fieldcompanion.work

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import br.com.fieldcompanion.R
import br.com.fieldcompanion.data.DownloadJobState
import br.com.fieldcompanion.data.DownloadScheduler
import br.com.fieldcompanion.data.local.SessionGeneration
import br.com.fieldcompanion.data.model.DownloadEvent
import br.com.fieldcompanion.data.model.DownloadProgress
import br.com.fieldcompanion.data.model.DownloadStage
import br.com.fieldcompanion.store.OfflineDownloadPreferences
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed interface SiteDownloadAttempt {
    data class Finished(val event: DownloadEvent) : SiteDownloadAttempt
    data object SessionUnavailable : SiteDownloadAttempt
    data object InvalidGeneration : SiteDownloadAttempt
}

/** What the download job needs from the app (the session in production, a fake in tests). */
interface SiteDownloadHost {
    /** [onStarted] runs once the job has the session and download lock, before any transfer. */
    suspend fun runDownload(siteId: Long, workGeneration: String, onStarted: suspend () -> Unit): SiteDownloadAttempt
    fun downloadProgress(siteId: Long): Flow<DownloadProgress?>

    /** Cancels through the live session; false when there is none (the old job is cancelled by name). */
    fun cancelDownload(siteId: Long): Boolean
}

/** Entry point for persisted requests from APKs that used a worker per site. */
class SiteDownloadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val siteId = inputData.getLong(KEY_SITE_ID, -1L)
        val generation = SessionGeneration.parse(inputData.getString(KEY_SESSION_GENERATION))
        if (siteId < 0 || generation == null) return Result.failure()
        // Untagged requests may only reveal their site when WorkManager runs them. REPLACE
        // cancels this worker, so finish handing off the saved request even during cancellation.
        withContext(NonCancellable) {
            DownloadQueue.get(applicationContext).migrateLegacySites(generation, listOf(siteId))
        }
        return Result.success()
    }

    companion object {
        const val KEY_SITE_ID = "site_id"
        const val KEY_SESSION_GENERATION = "session_generation"
        const val TAG = "site-download"
        internal fun sessionTag(generation: SessionGeneration) = "$TAG-${generation.value}"
        fun uniqueName(siteId: Long, generation: SessionGeneration) = "${sessionTag(generation)}-$siteId"
    }
}

/**
 * Enter the foreground after the repository acquires its download lock. Join the progress
 * collector before switching sites so a late notification cannot overwrite the next site's progress.
 */
internal suspend fun runForegroundDownload(
    host: SiteDownloadHost,
    siteId: Long,
    generation: String,
    showProgress: suspend (DownloadProgress?) -> Unit,
): SiteDownloadAttempt = coroutineScope {
    val started = MutableStateFlow(false)
    val updates = launch {
        started.first { it }
        host.downloadProgress(siteId).filterNotNull()
            .distinctUntilChanged { a, b -> a.stage == b.stage && a.percent == b.percent }
            .collect { showProgress(it) }
    }
    try {
        host.runDownload(siteId, generation) {
            showProgress(null)
            started.value = true
        }
    } finally {
        updates.cancel()
    }
}

/** Android can refuse promotion in the background; continue under the ordinary work time limit. */
internal suspend fun CoroutineWorker.promoteDownload(info: ForegroundInfo) {
    try {
        setForeground(info)
    } catch (e: CancellationException) {
        throw e
    } catch (_: IllegalStateException) {
    }
}

internal data class BatchPosition(val index: Int, val total: Int)

/** The site-download notification: its own channel, progress and a Cancel action. */
internal class DownloadNotifications(private val context: Context) {

    fun foregroundInfo(
        siteId: Long,
        progress: DownloadProgress?,
        generation: String,
        requestId: UUID? = null,
        batch: BatchPosition? = null,
    ): ForegroundInfo {
        val localized = ContextCompat.getContextForLanguage(context)
        ensureChannel(localized)
        val id = if (batch != null) BATCH_NOTIFICATION_ID else notificationId(siteId)
        val cancel = PendingIntent.getBroadcast(
            context, id,
            Intent(context, DownloadCancelReceiver::class.java)
                .putExtra(SiteDownloadWorker.KEY_SITE_ID, siteId)
                .putExtra(SiteDownloadWorker.KEY_SESSION_GENERATION, generation)
                .apply {
                    if (requestId != null) data = Uri.fromParts(QUEUED_DOWNLOAD_SCHEME, requestId.toString(), null)
                },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val builder = NotificationCompat.Builder(localized, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(localized.getString(R.string.download_notification_title))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            // The site name or other inventory text never shows on the lock screen.
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .addAction(0, localized.getString(R.string.cancel), cancel)
        if (batch != null) {
            builder.setContentText(localized.getString(
                R.string.download_notification_batch_progress, batch.index, batch.total, progress?.percent ?: 0,
            )).setProgress(100, progress?.percent ?: 0, progress == null)
        } else if (progress == null) {
            builder.setContentText(localized.getString(R.string.download_notification_starting)).setProgress(100, 0, true)
        } else {
            builder.setContentText(
                localized.getString(
                    R.string.download_notification_progress,
                    progress.stage.ordinal + 1, DownloadStage.entries.size, progress.percent,
                ),
            ).setProgress(100, progress.percent, false)
        }
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(id, builder.build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(id, builder.build())
        }
    }

    fun refreshExistingChannel() {
        if (NotificationManagerCompat.from(context).getNotificationChannelCompat(CHANNEL_ID) != null) {
            ensureChannel(context)
        }
    }

    private fun ensureChannel(localized: Context) {
        // Re-register with the same ID to update the translated text and retain user settings.
        NotificationManagerCompat.from(context).createNotificationChannel(
            NotificationChannelCompat.Builder(CHANNEL_ID, NotificationManagerCompat.IMPORTANCE_LOW)
                .setName(localized.getString(R.string.download_channel_name))
                .setDescription(localized.getString(R.string.download_channel_description))
                .build(),
        )
    }

    companion object {
        const val CHANNEL_ID = "site_downloads"
        const val BATCH_NOTIFICATION_ID = 0x5E00_0000
        const val QUEUED_DOWNLOAD_SCHEME = "offline-download"
        fun notificationId(siteId: Long) = 0x5D00_0000 or (siteId and 0xFFFFFF).toInt()
    }
}

/**
 * Cancel the exact queued request addressed by the notification. Old notifications carry a site
 * and session instead of a request ID; continue to cancel their original unique work.
 */
class DownloadCancelReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.data?.scheme == DownloadNotifications.QUEUED_DOWNLOAD_SCHEME) {
            val id = runCatching { UUID.fromString(intent.data?.schemeSpecificPart) }.getOrNull() ?: return
            val pending = goAsync()
            CoroutineScope(Dispatchers.IO).launch {
                try {
                    DownloadQueue.get(context).cancelRequest(id)
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    Log.e(SiteDownloadWorker.TAG, "Could not cancel the queued download.", e)
                } finally {
                    pending.finish()
                }
            }
            return
        }
        val siteId = intent.getLongExtra(SiteDownloadWorker.KEY_SITE_ID, -1L)
        if (siteId < 0) return
        val handled = (context.applicationContext as? SiteDownloadHost)?.cancelDownload(siteId) == true
        if (handled) return
        val generation = SessionGeneration.parse(intent.getStringExtra(SiteDownloadWorker.KEY_SESSION_GENERATION)) ?: return
        WorkManager.getInstance(context.applicationContext).cancelUniqueWork(SiteDownloadWorker.uniqueName(siteId, generation))
    }
}

/**
 * Hands individual and batch downloads to WorkManager and projects the durable jobs onto Offline
 * sites. Requests from older APKs are replaced under their original unique names.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class WorkManagerDownloadScheduler(
    context: Context,
    private val generation: SessionGeneration,
    private val scope: CoroutineScope,
    unmetered: Flow<Boolean> = unmeteredNetwork(context.applicationContext),
) : DownloadScheduler {

    private val appContext = context.applicationContext
    private val workManager = WorkManager.getInstance(appContext)
    private val preferences = OfflineDownloadPreferences(appContext)
    private val sessionTag = SiteDownloadWorker.sessionTag(generation)
    private val queue = DownloadQueue.get(appContext)
    private val activeWork = activeDownloads(sessionTag)

    private val checkedSites = ConcurrentHashMap.newKeySet<Long>()
    private val pendingChecks = MutableStateFlow(1)

    init {
        scope.launch {
            try {
                updateQueue { queue.restore(generation) }
            } finally {
                pendingChecks.update { it - 1 }
            }
        }
    }

    override val activeJobs: StateFlow<Map<Long, DownloadJobState>?> =
        combine(workManager.getWorkInfosFlow(activeWork), unmetered, pendingChecks, queue.changes) {
            work, hasUnmeteredNetwork, pending, _ ->
            if (pending > 0) return@combine null
            buildMap<Long, DownloadJobState> {
                for (info in work) {
                    if (DownloadQueue.QUEUE_TAG in info.tags) putAll(queue.activeSites(info, hasUnmeteredNetwork))
                }
            }
        }.stateIn(scope, SharingStarted.Eagerly, null)

    override fun watch(siteIds: Collection<Long>) {
        val fresh = siteIds.filter { checkedSites.add(it) }
        if (fresh.isEmpty()) return
        pendingChecks.update { it + 1 }
        scope.launch {
            try {
                queue.migrateLegacySites(generation, fresh)
            } catch (e: Exception) {
                checkedSites.removeAll(fresh.toSet())
                if (e is CancellationException) throw e
                Log.e(SiteDownloadWorker.TAG, "Could not migrate the saved downloads.", e)
            } finally {
                pendingChecks.update { it - 1 }
            }
        }
    }

    override fun schedule(siteId: Long) = enqueue(listOf(siteId), batch = false)

    override fun scheduleAll(siteIds: List<Long>) = enqueue(siteIds, batch = true)

    private fun enqueue(siteIds: List<Long>, batch: Boolean) {
        val wifiOnly = preferences.wifiOnly
        scope.launch { updateQueue { queue.enqueue(generation, siteIds, batch, wifiOnly) } }
    }

    private suspend fun updateQueue(action: suspend () -> Unit) {
        try {
            action()
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Log.e(SiteDownloadWorker.TAG, "Could not update the download queue.", e)
        }
    }

    override suspend fun cancel(siteId: Long) = queue.cancelSite(generation, siteId)
}

internal fun WorkInfo.jobState(hasUnmeteredNetwork: Boolean): DownloadJobState = when {
    state == WorkInfo.State.RUNNING -> DownloadJobState.RUNNING
    state == WorkInfo.State.ENQUEUED && constraints.requiredNetworkType == NetworkType.UNMETERED &&
        !hasUnmeteredNetwork -> DownloadJobState.WAITING_FOR_WIFI
    else -> DownloadJobState.QUEUED
}

private fun unmeteredNetwork(context: Context): Flow<Boolean> = callbackFlow {
    val manager = context.getSystemService(ConnectivityManager::class.java)
    fun emitCurrentNetwork() {
        val capabilities = manager.getNetworkCapabilities(manager.activeNetwork)
        trySend(
            capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true &&
                capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED),
        )
    }
    val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) = emitCurrentNetwork()
        override fun onLost(network: Network) = emitCurrentNetwork()
    }
    manager.registerDefaultNetworkCallback(callback)
    emitCurrentNetwork()
    awaitClose { manager.unregisterNetworkCallback(callback) }
}.distinctUntilChanged()

internal fun offlineDownloadConstraints(wifiOnly: Boolean): Constraints = Constraints.Builder()
    .setRequiredNetworkType(if (wifiOnly) NetworkType.UNMETERED else NetworkType.NOT_REQUIRED)
    .build()
