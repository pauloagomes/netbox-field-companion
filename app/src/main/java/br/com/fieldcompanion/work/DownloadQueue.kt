package br.com.fieldcompanion.work

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkQuery
import androidx.work.await
import androidx.work.workDataOf
import br.com.fieldcompanion.data.DownloadJobState
import br.com.fieldcompanion.data.local.SessionGeneration
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * A session has one WorkManager chain. Update all adds one worker. Individual requests appended
 * during an update stay BLOCKED until the batch ends, so their runtime budgets don't start early.
 */
internal class DownloadQueue private constructor(private val context: Context) {
    private val workManager get() = WorkManager.getInstance(context)
    private val checkpoints = context.getSharedPreferences("offline_download_checkpoints", Context.MODE_PRIVATE)
    private val gate = Mutex()
    // Migrated requests retain their original constraints outside the chain. Only eligible
    // requests try to acquire this lock, and a busy lock triggers a WorkManager retry.
    val transferLock = Mutex()
    private val running = mutableMapOf<UUID, RunningSite>()
    val changes = MutableStateFlow(0L)

    private data class RunningSite(val siteId: Long, val job: Job, val started: Boolean = false)

    suspend fun enqueue(generation: SessionGeneration, sites: List<Long>, batch: Boolean, wifiOnly: Boolean) {
        if (sites.isEmpty()) return
        gate.withLock {
            withContext(Dispatchers.IO) {
                val queued = workManager.getWorkInfos(activeDownloads(QUEUE_TAG)).get()
                pruneCheckpoints(queued)
                val sessionTag = SiteDownloadWorker.sessionTag(generation)
                val sessionWork = queued.filter { sessionTag in it.tags }
                // Reconcile a cancellation interrupted before its constraints were cleared.
                for (work in sessionWork) releaseIfEmpty(work)
                if (batch && sessionWork.any { BATCH_TAG in it.tags && remaining(it).isNotEmpty() }) return@withContext
                val taken = sessionWork.flatMapTo(hashSetOf(), ::remaining)
                val available = sites.distinct().filterNot { it in taken }
                if (available.isEmpty()) return@withContext
                val tags = available.map(::siteTag) +
                    listOf(sessionTag, SiteDownloadWorker.TAG, QUEUE_TAG) +
                    if (batch) listOf(BATCH_TAG) else emptyList()
                val policy = if (sessionWork.isEmpty()) ExistingWorkPolicy.KEEP else ExistingWorkPolicy.APPEND_OR_REPLACE
                currentCoroutineContext().ensureActive()
                workManager.enqueueUniqueWork(
                    chainName(generation),
                    policy,
                    request(generation.value, tags, offlineDownloadConstraints(wifiOnly)),
                ).await()
            }
        }
    }

    suspend fun restore(generation: SessionGeneration) {
        gate.withLock {
            withContext(Dispatchers.IO) {
                val sessionTag = SiteDownloadWorker.sessionTag(generation)
                val work = workManager.getWorkInfos(activeDownloads(sessionTag)).get()
                pruneCheckpoints(workManager.getWorkInfos(activeDownloads(QUEUE_TAG)).get())
                for (info in work) {
                    if (QUEUE_TAG in info.tags) {
                        releaseIfEmpty(info)
                    } else {
                        legacySiteId(info, sessionTag)?.let { replaceLegacy(generation, it) }
                    }
                }
            }
        }
    }

    suspend fun migrateLegacySites(generation: SessionGeneration, sites: Collection<Long>) {
        gate.withLock {
            withContext(Dispatchers.IO) {
                val work = workManager.getWorkInfos(activeDownloads(SiteDownloadWorker.TAG)).get()
                if (work.any { QUEUE_TAG !in it.tags }) {
                    for (siteId in sites) replaceLegacy(generation, siteId)
                }
            }
        }
    }

    private suspend fun replaceLegacy(generation: SessionGeneration, siteId: Long) {
        val name = SiteDownloadWorker.uniqueName(siteId, generation)
        val old = workManager.getWorkInfosForUniqueWork(name).get()
            .firstOrNull { !it.state.isFinished && QUEUE_TAG !in it.tags } ?: return
        val matching = workManager.getWorkInfos(activeDownloads(SiteDownloadWorker.sessionTag(generation))).get()
        if (matching.any { QUEUE_TAG in it.tags && siteId in remaining(it) }) {
            workManager.cancelUniqueWork(name).await()
            return
        }

        val tags = listOf(siteTag(siteId), SiteDownloadWorker.sessionTag(generation), SiteDownloadWorker.TAG, QUEUE_TAG)
        // REPLACE cancels the original and inserts the new request together. Keep this request
        // outside the serial chain so its Wi-Fi constraint cannot gate a later cellular download.
        workManager.enqueueUniqueWork(name, ExistingWorkPolicy.REPLACE, request(generation.value, tags, old.constraints)).await()
    }

    private fun legacySiteId(work: WorkInfo, sessionTag: String): Long? =
        work.tags.firstNotNullOfOrNull { tag ->
            tag.takeIf { it.startsWith("$sessionTag-") }?.removePrefix("$sessionTag-")?.toLongOrNull()
        }

    suspend fun activeSites(work: WorkInfo, hasUnmeteredNetwork: Boolean): Map<Long, DownloadJobState> = gate.withLock {
        val active = running[work.id]?.takeIf { it.started }?.siteId
        val waiting = if (work.state == WorkInfo.State.RUNNING) DownloadJobState.QUEUED else work.jobState(hasUnmeteredNetwork)
        remaining(work).associateWith { siteId -> if (siteId == active) DownloadJobState.RUNNING else waiting }
    }

    /** Session cleanup must wait for any migration that is replacing an old request. */
    suspend fun cancelAll() {
        gate.withLock {
            workManager.cancelAllWorkByTag(SiteDownloadWorker.TAG).await()
        }
    }

    suspend fun cancelSite(generation: SessionGeneration, siteId: Long) {
        val jobs = gate.withLock {
            withContext(Dispatchers.IO) {
                val jobs = workManager.getWorkInfos(activeDownloads(SiteDownloadWorker.sessionTag(generation))).get()
                    .filter { QUEUE_TAG in it.tags && siteId in siteIds(it.tags) }
                    .mapNotNull { work -> skip(work, setOf(siteId)) }
                // Also cancel old requests and standalone replacements, which have no dependents.
                workManager.cancelUniqueWork(SiteDownloadWorker.uniqueName(siteId, generation)).await()
                jobs
            }
        }
        jobs.forEach { it.cancelAndJoin() }
    }

    /** A notification targets its own request, even if a newer one now exists for the same site. */
    suspend fun cancelRequest(id: UUID) {
        val job = gate.withLock {
            withContext(Dispatchers.IO) {
                val work = workManager.getWorkInfoById(id).get()?.takeUnless { it.state.isFinished } ?: return@withContext null
                if (QUEUE_TAG !in work.tags) return@withContext null
                skip(work, siteIds(work.tags).toSet())
            }
        }
        job?.cancelAndJoin()
    }

    suspend fun hasPendingSites(id: UUID, sites: List<Long>): Boolean = gate.withLock {
        val excluded = skipped(id)
        sites.any { it !in excluded }
    }

    suspend fun runSite(
        id: UUID,
        siteId: Long,
        transfer: suspend () -> SiteDownloadAttempt,
    ): SiteDownloadAttempt? = supervisorScope {
        val task = gate.withLock {
            if (siteId in skipped(id)) return@supervisorScope null
            async(start = CoroutineStart.LAZY) {
                val attempt = transfer()
                if (attempt is SiteDownloadAttempt.Finished) {
                    // Completed attempts are skipped after a restart or loss of Wi-Fi mid-batch.
                    withContext(NonCancellable + Dispatchers.IO) {
                        gate.withLock { recordSkipped(id, setOf(siteId)) }
                    }
                }
                attempt
            }.also { running[id] = RunningSite(siteId, it) }
        }
        try {
            task.await()
        } catch (e: CancellationException) {
            currentCoroutineContext().ensureActive()
            if (hasPendingSites(id, listOf(siteId))) throw e
            null
        } finally {
            withContext(NonCancellable) {
                gate.withLock {
                    if (running[id]?.job === task) running.remove(id)
                    changes.update { it + 1 }
                }
            }
        }
    }

    suspend fun markStarted(id: UUID) = gate.withLock {
        running[id]?.let { running[id] = it.copy(started = true) }
        changes.update { it + 1 }
    }

    private fun remaining(work: WorkInfo) = siteIds(work.tags).filterNot(skipped(work.id)::contains)

    private fun skipped(id: UUID): Set<Long> =
        checkpoints.getStringSet(id.toString(), emptySet()).orEmpty().mapNotNullTo(hashSetOf(), String::toLongOrNull)

    private fun recordSkipped(id: UUID, sites: Set<Long>) {
        val all = skipped(id) + sites
        check(checkpoints.edit().putStringSet(id.toString(), all.mapTo(hashSetOf(), Long::toString)).commit()) {
            "Could not persist download queue progress."
        }
        changes.update { it + 1 }
    }

    private suspend fun skip(work: WorkInfo, sites: Set<Long>): Job? {
        recordSkipped(work.id, sites)
        val job = running[work.id]?.takeIf { it.siteId in sites }?.job
        job?.cancel()
        releaseIfEmpty(work)
        return job
    }

    private suspend fun releaseIfEmpty(work: WorkInfo) {
        if (work.constraints == Constraints.NONE || remaining(work).isNotEmpty()) return
        val generation = work.tags.firstNotNullOfOrNull { tag ->
            tag.takeIf { it.startsWith(SESSION_PREFIX) }?.removePrefix(SESSION_PREFIX)
        } ?: return
        // Cancelling a WorkManager prerequisite also cancels everything behind it. Let an empty
        // request succeed immediately, even if its original Wi-Fi constraint is still unmet.
        workManager.updateWork(request(generation, work.tags, Constraints.NONE, work.id)).get()
    }

    private fun pruneCheckpoints(work: List<WorkInfo>) {
        val live = work.mapTo(hashSetOf()) { it.id.toString() }
        val stale = checkpoints.all.keys - live
        if (stale.isNotEmpty()) checkpoints.edit().apply { stale.forEach { remove(it) } }.apply()
    }

    companion object {
        const val QUEUE_TAG = "offline-download-queue"
        const val BATCH_TAG = "offline-update-all"
        private const val SITE_PREFIX = "offline-queue-site:"
        private const val SESSION_PREFIX = "offline-queue-session:"
        private var instance: Pair<Context, DownloadQueue>? = null

        @Synchronized
        fun get(context: Context): DownloadQueue {
            val app = context.applicationContext
            instance?.let { (owner, queue) -> if (owner === app) return queue }
            return DownloadQueue(app).also { instance = app to it }
        }

        fun chainName(generation: SessionGeneration) = "$QUEUE_TAG-${generation.value}"

        fun siteTag(siteId: Long) = "$SITE_PREFIX$siteId"

        fun siteIds(tags: Set<String>): List<Long> = tags.mapNotNull {
            it.takeIf { tag -> tag.startsWith(SITE_PREFIX) }?.removePrefix(SITE_PREFIX)?.toLongOrNull()
        }.sorted()

        private fun request(generation: String, tags: Iterable<String>, constraints: Constraints, id: UUID? = null) =
            OneTimeWorkRequestBuilder<QueuedSiteDownloadWorker>()
                .setInputData(workDataOf(SiteDownloadWorker.KEY_SESSION_GENERATION to generation))
                .setConstraints(constraints)
                .apply {
                    tags.forEach(::addTag)
                    addTag("$SESSION_PREFIX$generation")
                    if (id != null) setId(id)
                }
                .build()
    }
}

internal fun activeDownloads(tag: String): WorkQuery = WorkQuery.Builder.fromTags(listOf(tag))
    .addStates(listOf(WorkInfo.State.ENQUEUED, WorkInfo.State.RUNNING, WorkInfo.State.BLOCKED))
    .build()
