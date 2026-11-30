package br.com.fieldcompanion

import androidx.annotation.StringRes
import android.app.Application
import br.com.fieldcompanion.data.FieldRepository
import br.com.fieldcompanion.data.ConnectionRetry
import br.com.fieldcompanion.data.model.DownloadEvent
import br.com.fieldcompanion.data.model.DownloadProgress
import br.com.fieldcompanion.work.SiteDownloadAttempt
import br.com.fieldcompanion.work.SiteDownloadHost
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import br.com.fieldcompanion.data.fake.FakeFieldRepository
import br.com.fieldcompanion.data.local.AesGcmPlanImageCipher
import br.com.fieldcompanion.data.local.DirectoryPlanImages
import br.com.fieldcompanion.data.local.PendingTokenRevocations
import br.com.fieldcompanion.data.local.PlanImageFiles
import br.com.fieldcompanion.data.local.TokenRevocations
import br.com.fieldcompanion.store.AndroidPendingTokenRevocations
import br.com.fieldcompanion.data.local.PlanImageRevocation
import br.com.fieldcompanion.store.PlanImageKey
import br.com.fieldcompanion.data.local.MissingCacheOwner
import br.com.fieldcompanion.data.local.NetBoxCredentials
import br.com.fieldcompanion.data.local.SessionCleanupTarget
import br.com.fieldcompanion.data.local.SessionGeneration
import br.com.fieldcompanion.data.local.SessionRecovery
import br.com.fieldcompanion.data.local.RevocationNotSecured
import br.com.fieldcompanion.data.local.SignInCooldown
import br.com.fieldcompanion.data.local.SignInAttempts
import br.com.fieldcompanion.data.FieldError
import br.com.fieldcompanion.data.fieldResult
import android.os.SystemClock
import br.com.fieldcompanion.netbox.NetBoxClient
import br.com.fieldcompanion.netbox.NetBoxFieldRepository
import br.com.fieldcompanion.store.AndroidCredentialStore
import br.com.fieldcompanion.store.AndroidSessionCleanupMarker
import br.com.fieldcompanion.store.RoomLocalStore
import br.com.fieldcompanion.store.UnreadableKeystoreFile
import br.com.fieldcompanion.work.DownloadQueue
import br.com.fieldcompanion.work.WorkManagerDownloadScheduler
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import br.com.fieldcompanion.ui.photos.PhotoBitmaps
import br.com.fieldcompanion.ui.photos.PhotosViewModel
import br.com.fieldcompanion.ui.photos.photoCaptureDirectory
import br.com.fieldcompanion.ui.photos.cleanOldPhotoCaptures
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

class FieldCompanionApp : Application(), SiteDownloadHost {
    internal val session by lazy { FieldSession(this) }

    override suspend fun runDownload(siteId: Long, workGeneration: String, onStarted: suspend () -> Unit): SiteDownloadAttempt =
        session.runDownload(siteId, workGeneration, onStarted)

    override fun downloadProgress(siteId: Long): Flow<DownloadProgress?> = session.downloadProgress(siteId)

    override fun cancelDownload(siteId: Long) = session.cancelDownload(siteId)

    override fun onCreate() {
        super.onCreate()
        // A killed process leaves its camera file behind. One from the last hour can still be resumed.
        cleanOldPhotoCaptures(this)
    }
}

internal class FieldSession(private val app: Application) {
    class Active(
        val credentials: NetBoxCredentials?,
        val generation: SessionGeneration,
        val repository: FieldRepository,
        val store: RoomLocalStore,
        val toggleOffline: (() -> Unit)?,
        internal val download: suspend (Long, suspend () -> Unit) -> DownloadEvent,
        internal val job: Job,
        /** Encrypted plan backgrounds of the signed-in store; null in sample mode. */
        val planImages: PlanImageFiles? = null,
        internal val photoTechnician: MutableStateFlow<String?>,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val changes = Mutex()
    private val credentials = AndroidCredentialStore(app)
    private val prefs = app.getSharedPreferences("field_companion_mode", Application.MODE_PRIVATE)
    // Existing databases contain sample data. The signed-in store starts separately.
    private val sampleStore = RoomLocalStore(app)
    private val planImageKey = PlanImageKey("field_companion_signed_in_plan_images_key")
    private val signedInImages = File(app.filesDir, "signed-in-plan-backgrounds")
    private val signedInStore = RoomLocalStore(
        app, "field-companion-signed-in.db", "field_companion_signed_in_db_key", "field_companion_signed_in_db.key",
        signedInImages,
        // Reset or destructive migration: new image key first, then the files, like sign-out.
        imageRevocation = PlanImageRevocation(
            File(app.noBackupFilesDir, "field_companion_signed_in_plan_images.revoke"),
            revokeKey = planImageKey::delete,
            deleteImages = { check(signedInImages.deleteRecursively()) { "Could not delete plan images." } },
        ),
    )
    val signInCooldown = SignInCooldown()
    /** The password sign-in in progress; it outlives the screen (see [SignInAttempts]). */
    val passwordSignIn = SignInAttempts<NetBoxClient.VerifiedConnection>(
        scope, signInCooldown, SystemClock::elapsedRealtime, isRefusal = { it == FieldError.Unauthorized },
    )
    val pendingRevocations: PendingTokenRevocations = AndroidPendingTokenRevocations(app)
    private val revocations = TokenRevocations(pendingRevocations, NetBoxClient::revoke, NetBoxClient.REVOKE_TIMEOUT_MILLIS)
    private val recovery = SessionRecovery(
        AndroidSessionCleanupMarker(app),
        credentials,
        signedInStore::hasLocalArtifacts,
        ::deleteSessionData,
        secureRevocation = revocations::secure,
    )
    private val started = MutableStateFlow(false)
    private val current = MutableStateFlow<Active?>(null)
    private val changing = MutableStateFlow(false)
    private val cleanup = MutableStateFlow(false)
    private val error = MutableStateFlow<Int?>(null) // string resource shown on Sign in
    val foreground = MutableStateFlow(false)
    val ready = started.asStateFlow()
    val active = current.asStateFlow()
    val busy = changing.asStateFlow()
    val cleanupRequired = cleanup.asStateFlow()
    val message = error.asStateFlow()

    init {
        scope.launch {
            var restored: NetBoxCredentials? = null
            try {
                val stored = recovery.restoreCredentials()
                restored = stored
                current.value = if (stored != null) {
                    restoreSignedIn(stored)
                } else if (BuildConfig.DEBUG) {
                    restoreSampleMode()
                } else null
            } catch (_: MissingCacheOwner) {
                cleanup.value = true
                error.value = R.string.session_orphan_cache
            } catch (_: RevocationNotSecured) {
                cleanup.value = true
                error.value = R.string.session_revocation_pending
            } catch (_: UnreadableKeystoreFile) {
                cleanup.value = true
                error.value = R.string.session_credentials_lost
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                cleanup.value = true
                error.value = R.string.session_settings_unreadable
            }
            // Snapshot before enabling sign-in, so the retry cannot see a token being provisioned.
            val entries = runCatching { pendingRevocations.all() }.getOrDefault(emptyList())
            started.value = true
            launch { revocations.retryAll(inUse = current.value?.credentials ?: restored, entries = entries) }
        }
    }

    private suspend fun restoreSignedIn(stored: NetBoxCredentials): Active {
        val client = NetBoxClient(stored)
        val generation = stored.generation ?: SessionGeneration.create()
        val canonical = NetBoxCredentials(client.serverUrl, stored.token.trim(), generation, stored.certificateSha256, stored.ownedTokenId)
        if (stored.generation == null || stored.url != canonical.url || stored.token != canonical.token) {
            credentials.save(canonical)
        }
        return open(generation, canonical, client, restoreTechnician = true)
    }

    private suspend fun restoreSampleMode(): Active? {
        val stored = withContext(Dispatchers.IO) {
            if (prefs.getBoolean(SAMPLE_MODE, false)) prefs.getString(SAMPLE_GENERATION, "") else null
        } ?: return null
        val generation = if (stored.isEmpty()) {
            SessionGeneration.create().also { setSampleGeneration(it) }
        } else {
            checkNotNull(SessionGeneration.parse(stored)) { "Could not restore sample mode." }
        }
        return open(generation, null, null)
    }

    fun save(verified: NetBoxClient.VerifiedConnection) = change(R.string.session_save_failed) {
        val input = verified.credentials
        val active = current.value
        val previous = active?.credentials
        if (previous?.url == input.url && previous.token == input.token) {
            if (previous.certificateSha256 == input.certificateSha256) {
                active.photoTechnician.value = verified.authenticatedUsername
                return@change
            }
            // Same account, another trusted certificate: keep the data, reconnect with the new pin.
            val updated = NetBoxCredentials(previous.url, previous.token, active.generation, input.certificateSha256, previous.ownedTokenId)
            credentials.save(updated)
            active.job.cancelAndJoin()
            current.value = open(active.generation, updated, NetBoxClient(updated), technician = verified.authenticatedUsername)
            return@change
        }
        val generation = SessionGeneration.create()
        val stored = NetBoxCredentials(input.url, input.token, generation, input.certificateSha256, input.ownedTokenId)
        revocations.saveForSession(stored) {
            cleanup.value = true
            recovery.cleanUp(SessionCleanupTarget.SIGNED_IN)
            cleanup.value = false
            credentials.save(stored)
        }
        current.value = open(generation, stored, NetBoxClient(stored), technician = verified.authenticatedUsername)
        scope.launch { revocations.tryNow(previous) }
    }

    fun useSampleData() {
        if (!BuildConfig.DEBUG || current.value != null) return
        change(R.string.session_sample_failed) {
            val generation = SessionGeneration.create()
            setSampleGeneration(generation)
            current.value = open(generation, null, null, seedSample = true)
        }
    }

    fun signOut() = change(R.string.session_clear_failed, allowCleanup = true) {
        val stored = current.value?.credentials
        cleanup.value = true
        recovery.cleanUp(SessionCleanupTarget.ALL)
        // The marker and local cleanup are complete before any remote revocation.
        scope.launch { revocations.tryNow(stored) }
    }

    private fun change(@StringRes message: Int, allowCleanup: Boolean = false, action: suspend () -> Unit) {
        if (changing.value || !started.value || (cleanup.value && !allowCleanup)) return
        changing.value = true
        error.value = null
        scope.launch {
            try {
                changes.withLock { action() }
                cleanup.value = false
            } catch (e: CancellationException) {
                throw e
            } catch (_: RevocationNotSecured) {
                error.value = R.string.session_revocation_pending
            } catch (_: Exception) {
                error.value = message
            } finally {
                changing.value = false
            }
        }
    }

    private suspend fun setSampleGeneration(generation: SessionGeneration?) = withContext(Dispatchers.IO) {
        val edit = prefs.edit().putBoolean(SAMPLE_MODE, generation != null)
        if (generation == null) edit.remove(SAMPLE_GENERATION) else edit.putString(SAMPLE_GENERATION, generation.value)
        check(edit.commit()) { "Could not update sample mode." }
    }

    private suspend fun deleteSessionData(target: SessionCleanupTarget) {
        current.value?.job?.cancelAndJoin()
        current.value = null
        PhotosViewModel.clearSessionCaptureState()
        PhotoBitmaps.clear()
        withContext(Dispatchers.IO) {
            check(photoCaptureDirectory(app).deleteRecursively()) { "Could not delete camera captures." }
        }
        setSampleGeneration(null)
        DownloadQueue.get(app).cancelAll()
        if (target == SessionCleanupTarget.ALL) sampleStore.clearAll() else sampleStore.close()
        signedInStore.clearAll() // deletes the images folder too
        planImageKey.delete()    // and any image file left anywhere can no longer be decrypted
    }

    private fun open(
        generation: SessionGeneration,
        stored: NetBoxCredentials?,
        client: NetBoxClient?,
        seedSample: Boolean = false,
        technician: String? = null,
        restoreTechnician: Boolean = false,
    ): Active {
        val job = SupervisorJob(scope.coroutineContext[Job])
        val sessionScope = CoroutineScope(job + Dispatchers.Main.immediate)
        val monitor = client?.let { ConnectivityMonitor(app, it, foreground, sessionScope) }
        val store = if (stored == null) sampleStore else signedInStore
        val sampleOnline = if (BuildConfig.DEBUG && monitor == null) MutableStateFlow(true) else null
        val scheduler = WorkManagerDownloadScheduler(app, generation, sessionScope)
        // Plan backgrounds are AES-GCM files under a Keystore key, in the folder the store deletes.
        val images = if (stored != null) DirectoryPlanImages(store.imagesDir, AesGcmPlanImageCipher(planImageKey::getOrCreate)) else null
        // A signed-in session reads NetBox itself; sample data stays a debug-only, separate store.
        val repository: FieldRepository
        val download: suspend (Long, suspend () -> Unit) -> DownloadEvent
        val photoTechnician = MutableStateFlow(technician)
        if (client != null && monitor != null) {
            if (restoreTechnician) {
                // Keep offline start-up usable. A later reconnection can try again if the check fails.
                sessionScope.launch {
                    monitor.online.collectLatest { online ->
                        if (online && photoTechnician.value == null) {
                            val username = fieldResult { client.authenticatedUsername() }.getOrNull()
                            photoTechnician.compareAndSet(null, username)
                        }
                    }
                }
            }
            val netbox = NetBoxFieldRepository(
                client = client,
                store = store,
                appScope = sessionScope,
                scheduler = scheduler,
                connection = monitor.online,
                // Same folder the store deletes with its site and on sign-out; excluded from backups.
                planImages = images,
                photoTechnician = photoTechnician.asStateFlow(),
                connectionRetry = ConnectionRetry(sessionScope, monitor::checkNow),
            )
            repository = netbox
            download = netbox::runDownload
        } else {
            val sample = FakeFieldRepository(
                store = store,
                appScope = sessionScope,
                scheduler = scheduler,
                seedSampleData = seedSample,
                canSeed = { !store.offlineResetPending.value },
                sampleInventory = stored == null,
                connection = sampleOnline,
            )
            repository = sample
            download = sample::runDownload
        }
        sessionScope.launch {
            fieldResult { store.downloads().map { it.siteId } }.onSuccess(scheduler::watch)
        }
        val toggle: (() -> Unit)? = when {
            !BuildConfig.DEBUG -> null
            monitor != null -> ({ monitor.simulatedOffline.value = !monitor.simulatedOffline.value })
            sampleOnline != null -> ({ sampleOnline.value = !sampleOnline.value })
            else -> null
        }
        return Active(stored, generation, repository, store, toggle, download, job, images, photoTechnician)
    }

    /** Progress of [siteId]'s download in the live session (null when none runs). */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun downloadProgress(siteId: Long): Flow<DownloadProgress?> =
        current.flatMapLatest { it?.repository?.downloadProgress?.map { all -> all[siteId] } ?: flowOf(null) }

    /**
     * The notification's Cancel: the repository stops the job and keeps the previous copy. False
     * when no session is open yet (or any more): the caller cancels the job in WorkManager itself.
     */
    fun cancelDownload(siteId: Long): Boolean {
        val repository = current.value?.repository ?: return false
        repository.cancelDownload(siteId)
        return true
    }

    /** A worker retries during a session reload, and stops when its generation is gone. */
    suspend fun runDownload(
        siteId: Long,
        workGeneration: String,
        onStarted: suspend () -> Unit,
    ): SiteDownloadAttempt {
        var task: Deferred<DownloadEvent>? = null
        try {
            val unavailable = withContext(Dispatchers.Main.immediate) {
                val session = current.value
                when {
                    !started.value -> SiteDownloadAttempt.SessionUnavailable
                    session == null || cleanup.value || !session.generation.accepts(workGeneration) ->
                        SiteDownloadAttempt.InvalidGeneration
                    changing.value -> SiteDownloadAttempt.SessionUnavailable
                    else -> {
                        // Sign-out and worker cancellation both join writes before releasing the store.
                        task = CoroutineScope(session.job + Dispatchers.IO).async(start = CoroutineStart.LAZY) {
                            session.download(siteId, onStarted)
                        }
                        null
                    }
                }
            }
            return unavailable ?: SiteDownloadAttempt.Finished(checkNotNull(task).await())
        } finally {
            task?.let { withContext(NonCancellable) { it.cancelAndJoin() } }
        }
    }

    private companion object {
        const val SAMPLE_MODE = "sample_mode"
        const val SAMPLE_GENERATION = "sample_generation"
    }
}
