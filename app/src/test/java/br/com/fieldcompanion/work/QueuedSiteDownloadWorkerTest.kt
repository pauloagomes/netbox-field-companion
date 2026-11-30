package br.com.fieldcompanion.work

import android.app.Application
import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.ForegroundUpdater
import androidx.work.ListenableWorker
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import androidx.work.workDataOf
import br.com.fieldcompanion.data.DownloadJobState
import br.com.fieldcompanion.data.local.SessionGeneration
import br.com.fieldcompanion.data.model.DownloadEvent
import br.com.fieldcompanion.data.model.DownloadProgress
import br.com.fieldcompanion.data.model.DownloadStage
import com.google.common.util.concurrent.SettableFuture
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowPausedLooper

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = QueuedSiteDownloadWorkerTest.HostApp::class)
class QueuedSiteDownloadWorkerTest {
    class HostApp : Application(), SiteDownloadHost {
        val transfers = Channel<Long>(Channel.UNLIMITED)
        private val main by lazy { Handler(Looper.getMainLooper()) }
        val finishSite = Channel<Unit>()
        val saved = MutableStateFlow(mapOf(1L to 0, 2L to 0, 3L to 0))
        private val progress = MutableStateFlow<DownloadProgress?>(null)

        var refusal: SiteDownloadAttempt? = null
        val attempts = CopyOnWriteArrayList<Long>()

        override suspend fun runDownload(siteId: Long, workGeneration: String, onStarted: suspend () -> Unit): SiteDownloadAttempt {
            attempts += siteId
            refusal?.let { return it }
            onStarted()
            progress.value = DownloadProgress(siteId, DownloadStage.DEVICES, 37, 100)
            transfers.send(siteId)
            wakeMain()
            try {
                finishSite.receive()
                saved.value += siteId to 1
                return SiteDownloadAttempt.Finished(DownloadEvent.Completed(siteId, 1_000))
            } finally {
                progress.value = null
            }
        }

        /** Wakes a test blocked in [awaitOnMain] exactly when the fake reaches a checkpoint. */
        fun wakeMain() {
            main.post {}
        }

        override fun downloadProgress(siteId: Long) = progress
        override fun cancelDownload(siteId: Long) = false
    }

    private val app get() = ApplicationProvider.getApplicationContext<HostApp>()
    private val manager get() = WorkManager.getInstance(app)
    private val queue get() = DownloadQueue.get(app)
    private val generation = SessionGeneration.create()

    @Before fun setUp() {
        val config = Configuration.Builder().setExecutor(SynchronousExecutor()).build()
        WorkManagerTestInitHelper.initializeTestWorkManager(app, config)
    }

    private fun info(id: UUID) = requireNotNull(manager.getWorkInfoById(id).get())

    private fun requests() = manager.getWorkInfosForUniqueWork(DownloadQueue.chainName(generation)).get()

    /**
     * Runs the main looper (WorkManager starts workers there) until [ready] holds. It has no deadline:
     * the test thread sleeps in poll until a main-thread message arrives, and the fake posts one at
     * each checkpoint, so a loaded machine only slows the test down instead of failing it. The poll
     * interval is only a backstop for WorkManager callbacks that do not post to the main thread.
     */
    private fun <T : Any> awaitOnMain(ready: () -> T?): T {
        val looper = Shadow.extract<ShadowPausedLooper>(Looper.getMainLooper())
        while (true) {
            looper.idle()
            ready()?.let { return it }
            looper.poll(MAIN_POLL_MILLIS)
        }
    }

    private fun expectTransfer(siteId: Long) {
        assertEquals(siteId, awaitOnMain { app.transfers.tryReceive().getOrNull() })
    }

    @Test fun batchWaitsForWifiAndTheIndividualRequestStaysBlockedUntilItEnds() = runBlocking {
        queue.enqueue(generation, listOf(1, 2, 3), batch = true, wifiOnly = true)
        queue.enqueue(generation, listOf(1, 2, 3), batch = true, wifiOnly = true)
        val batch = requests().single()
        assertEquals((1L..3L).associateWith { DownloadJobState.WAITING_FOR_WIFI }, queue.activeSites(batch, false))

        val driver = requireNotNull(WorkManagerTestInitHelper.getTestDriver(app))
        driver.setAllConstraintsMet(batch.id)
        expectTransfer(1)
        queue.enqueue(generation, listOf(4), batch = false, wifiOnly = false)
        val individual = requests().single { it.id != batch.id }
        assertEquals(WorkInfo.State.BLOCKED, individual.state)
        assertEquals(
            mapOf(1L to DownloadJobState.RUNNING, 2L to DownloadJobState.QUEUED, 3L to DownloadJobState.QUEUED),
            queue.activeSites(info(batch.id), true),
        )

        app.finishSite.send(Unit)
        expectTransfer(2)
        assertEquals(WorkInfo.State.BLOCKED, info(individual.id).state)
        app.finishSite.send(Unit)
        expectTransfer(3)
        app.finishSite.send(Unit)
        expectTransfer(4)
        assertEquals(WorkInfo.State.SUCCEEDED, info(batch.id).state)
        app.finishSite.send(Unit)
    }

    @Test fun cancellingOneSiteStopsItAndContinuesTheBatch() = runBlocking {
        queue.enqueue(generation, listOf(1, 2, 3), batch = true, wifiOnly = true)
        val batch = requests().single()
        requireNotNull(WorkManagerTestInitHelper.getTestDriver(app)).setAllConstraintsMet(batch.id)
        expectTransfer(1)
        queue.cancelSite(generation, 1)
        expectTransfer(2)
        assertEquals(0, app.saved.value.getValue(1))
        app.finishSite.send(Unit)
        expectTransfer(3)
        app.finishSite.send(Unit)
    }

    @Test fun notificationCancelsTheBatchAndPreservesCompletedAndPreviousCopies() = runBlocking {
        queue.enqueue(generation, listOf(1, 2, 3), batch = true, wifiOnly = true)
        val request = requests().single()
        val foreground = CopyOnWriteArrayList<ForegroundInfo>()
        val worker = workerFor(request, foreground)
        val result = async(Dispatchers.Default) { worker.doWork() }
        expectTransfer(1)
        app.finishSite.send(Unit)
        expectTransfer(2)
        val notification = foreground.first { it.notification.extras.getCharSequence("android.text") == "Updating site 2 of 3 · 0%" }
        assertEquals(setOf(DownloadNotifications.BATCH_NOTIFICATION_ID), foreground.map { it.notificationId }.toSet())
        val cancel = notification.notification.actions.single()
        assertEquals("Cancel", cancel.title.toString())
        val intent = shadowOf(cancel.actionIntent).savedIntent
        assertEquals(request.id.toString(), intent.data?.schemeSpecificPart)
        // Deliver the notification's actual PendingIntent through the manifest receiver.
        result.invokeOnCompletion { app.wakeMain() }
        cancel.actionIntent.send()
        awaitOnMain { true.takeIf { result.isCompleted } }
        assertEquals(ListenableWorker.Result.success(), result.await())
        assertEquals(mapOf(1L to 1, 2L to 0, 3L to 0), app.saved.value)
        assertTrue(app.transfers.tryReceive().isFailure)
        assertEquals(emptyMap<Long, DownloadJobState>(), queue.activeSites(request, false))
    }

    @Test fun aRestartResumesAtTheFirstUnfinishedSite() = runBlocking {
        queue.enqueue(generation, listOf(1, 2, 3), batch = true, wifiOnly = true)
        val request = requests().single()
        val interrupted = async(Dispatchers.Default) { workerFor(request).doWork() }
        expectTransfer(1)
        app.finishSite.send(Unit)
        expectTransfer(2)

        interrupted.cancelAndJoin()
        assertEquals(mapOf(2L to DownloadJobState.WAITING_FOR_WIFI, 3L to DownloadJobState.WAITING_FOR_WIFI),
            queue.activeSites(request, false))

        val resumed = async(Dispatchers.Default) { workerFor(request).doWork() }
        expectTransfer(2)
        app.finishSite.send(Unit)
        expectTransfer(3)
        app.finishSite.send(Unit)
        assertEquals(ListenableWorker.Result.success(), resumed.await())
        assertEquals(mapOf(1L to 1, 2L to 1, 3L to 1), app.saved.value)
    }

    private fun workerFor(request: WorkInfo, foreground: MutableList<ForegroundInfo> = CopyOnWriteArrayList()): QueuedSiteDownloadWorker {
        return TestListenableWorkerBuilder<QueuedSiteDownloadWorker>(app)
            .setId(request.id)
            .setTags(request.tags.toList())
            .setInputData(workDataOf(SiteDownloadWorker.KEY_SESSION_GENERATION to generation.value))
            .setForegroundUpdater(ForegroundUpdater { _: Context, _: UUID, info: ForegroundInfo ->
                foreground += info
                SettableFuture.create<Void>().apply { set(null) }
            })
            .build()

    }

    @Test fun aMigratedWifiRequestDoesNotBlockASeparateCellularDownload() = runBlocking {
        val oldName = SiteDownloadWorker.uniqueName(7, generation)
        val old = OneTimeWorkRequestBuilder<SiteDownloadWorker>()
            .setConstraints(offlineDownloadConstraints(wifiOnly = true))
            .setInputData(workDataOf(SiteDownloadWorker.KEY_SITE_ID to 7L, SiteDownloadWorker.KEY_SESSION_GENERATION to generation.value))
            .addTag(SiteDownloadWorker.TAG)
            .addTag(SiteDownloadWorker.sessionTag(generation))
            .addTag(oldName)
            .build()
        manager.enqueueUniqueWork(oldName, ExistingWorkPolicy.KEEP, old).result.get()
        assertEquals(WorkInfo.State.ENQUEUED, info(old.id).state)

        queue.restore(generation)
        val migrated = manager.getWorkInfosForUniqueWork(oldName).get().single()
        assertTrue(migrated.id != old.id)
        assertTrue(DownloadQueue.QUEUE_TAG in migrated.tags)
        assertEquals(NetworkType.UNMETERED, migrated.constraints.requiredNetworkType)
        assertEquals(mapOf(7L to DownloadJobState.WAITING_FOR_WIFI), queue.activeSites(migrated, false))

        queue.enqueue(generation, listOf(4), batch = false, wifiOnly = false)
        expectTransfer(4)
        assertEquals(WorkInfo.State.ENQUEUED, info(migrated.id).state)
        app.finishSite.send(Unit)
    }

    @Test fun logoutCancelsReplacementsWhenItStartsDuringMigration() = runBlocking {
        val originals = (7L..8L).associateWith { siteId ->
            val old = OneTimeWorkRequestBuilder<SiteDownloadWorker>()
                .setConstraints(offlineDownloadConstraints(wifiOnly = true))
                .addTag(SiteDownloadWorker.TAG)
                .build()
            val name = SiteDownloadWorker.uniqueName(siteId, generation)
            manager.enqueueUniqueWork(name, ExistingWorkPolicy.KEEP, old).result.get()
            old.id
        }
        val pausedAfterFirstSite = CompletableDeferred<Unit>()
        val resumeMigration = CountDownLatch(1)
        val sites = object : AbstractCollection<Long>() {
            override val size = originals.size

            override fun iterator(): Iterator<Long> = sequence {
                yield(7L)
                pausedAfterFirstSite.complete(Unit)
                resumeMigration.await()
                yield(8L)
            }.iterator()
        }

        val migration = async { queue.migrateLegacySites(generation, sites) }
        try {
            pausedAfterFirstSite.await()
            val logout = async(start = CoroutineStart.UNDISPATCHED) { queue.cancelAll() }
            // One site is replaced and another is still legacy while cleanup waits for the gate.
            assertFalse(logout.isCompleted)
            assertEquals(WorkInfo.State.ENQUEUED, info(originals.getValue(8L)).state)

            resumeMigration.countDown()
            migration.await()
            logout.await()
        } finally {
            resumeMigration.countDown()
        }

        queue.migrateLegacySites(generation, originals.keys) // A late legacy worker cannot recreate work.
        for ((siteId, originalId) in originals) {
            val name = SiteDownloadWorker.uniqueName(siteId, generation)
            val replacement = manager.getWorkInfosForUniqueWork(name).get().single()
            assertTrue(replacement.id != originalId)
            assertEquals(WorkInfo.State.CANCELLED, replacement.state)
        }
        assertTrue(manager.getWorkInfos(activeDownloads(SiteDownloadWorker.TAG)).get().isEmpty())
    }

    @Test fun anUnknownLegacyJobMovesToTheQueueWhenWifiLetsItStart() = runBlocking {
        val oldName = SiteDownloadWorker.uniqueName(7, generation)
        val old = OneTimeWorkRequestBuilder<SiteDownloadWorker>()
            .setConstraints(offlineDownloadConstraints(wifiOnly = true))
            .setInputData(workDataOf(SiteDownloadWorker.KEY_SITE_ID to 7L, SiteDownloadWorker.KEY_SESSION_GENERATION to generation.value))
            .addTag(SiteDownloadWorker.TAG)
            .build()
        manager.enqueueUniqueWork(oldName, ExistingWorkPolicy.KEEP, old).result.get()
        queue.enqueue(generation, listOf(4), batch = false, wifiOnly = false)
        expectTransfer(4)
        assertEquals(WorkInfo.State.ENQUEUED, info(old.id).state)
        app.finishSite.send(Unit)

        requireNotNull(WorkManagerTestInitHelper.getTestDriver(app)).setAllConstraintsMet(old.id)
        val replacement = awaitOnMain {
            manager.getWorkInfosForUniqueWork(oldName).get().single().takeIf { it.id != old.id }
        }
        assertTrue(DownloadQueue.QUEUE_TAG in replacement.tags)
        assertEquals(NetworkType.UNMETERED, replacement.constraints.requiredNetworkType)
        assertEquals(listOf(4L), app.attempts)
    }

    @Test fun aTemporarilyUnavailableSessionRetriesWithoutCompletingTheSite() = runBlocking {
        queue.enqueue(generation, listOf(1, 2), batch = true, wifiOnly = true)
        val request = requests().single()
        app.refusal = SiteDownloadAttempt.SessionUnavailable

        assertEquals(ListenableWorker.Result.retry(), workerFor(request).doWork())
        assertEquals(listOf(1L), app.attempts)
        assertEquals(setOf(1L, 2L), queue.activeSites(request, false).keys)

        app.refusal = null
        val retry = async(Dispatchers.Default) { workerFor(request).doWork() }
        expectTransfer(1)
        app.finishSite.send(Unit)
        expectTransfer(2)
        app.finishSite.send(Unit)
        assertEquals(ListenableWorker.Result.success(), retry.await())
    }

    @Test fun anInvalidGenerationEndsTheBatchWithoutCompletingAnySite() = runBlocking {
        queue.enqueue(generation, listOf(1, 2), batch = true, wifiOnly = true)
        val request = requests().single()
        val foreground = CopyOnWriteArrayList<ForegroundInfo>()
        app.refusal = SiteDownloadAttempt.InvalidGeneration

        assertEquals(ListenableWorker.Result.success(), workerFor(request, foreground).doWork())
        assertEquals(listOf(1L), app.attempts)
        assertEquals(setOf(1L, 2L), queue.activeSites(request, false).keys)
        assertTrue(foreground.isEmpty())
        assertTrue(app.transfers.tryReceive().isFailure)
    }

    private companion object {
        const val MAIN_POLL_MILLIS = 50L
    }

    @Test fun cancellingTheLastWifiOnlySiteUnblocksAnIndividualRequest() = runBlocking {
        queue.enqueue(generation, listOf(1), batch = true, wifiOnly = true)
        val batch = requests().single()
        queue.enqueue(generation, listOf(4), batch = false, wifiOnly = false)
        assertEquals(WorkInfo.State.BLOCKED, requests().single { it.id != batch.id }.state)

        queue.cancelSite(generation, 1)
        expectTransfer(4)
        assertEquals(WorkInfo.State.SUCCEEDED, info(batch.id).state)
        app.finishSite.send(Unit)
    }
}
