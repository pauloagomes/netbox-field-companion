package br.com.fieldcompanion.work

import android.app.Application
import android.content.Context
import android.content.pm.ServiceInfo
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import br.com.fieldcompanion.data.local.SessionGeneration
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import androidx.work.ForegroundInfo
import androidx.work.ForegroundUpdater
import androidx.work.ListenableWorker
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.workDataOf
import br.com.fieldcompanion.data.model.DownloadEvent
import br.com.fieldcompanion.data.model.DownloadProgress
import br.com.fieldcompanion.data.model.DownloadStage
import com.google.common.util.concurrent.ListenableFuture
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The site download runs as a long-running (foreground, dataSync) job, past WorkManager's ~10 minutes. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = SiteDownloadWorkerTest.HostApp::class)
class SiteDownloadWorkerTest {

    /**
     * A download that takes 11 minutes (virtual time) and reports two stages, behind one download
     * lock like the repository's. [sessionOpen] false: no live session yet (Cancel is not handled).
     */
    class HostApp : Application(), SiteDownloadHost {
        val progress = MutableStateFlow<DownloadProgress?>(null)
        val cancelled = CopyOnWriteArrayList<Long>()
        val lock = Mutex()
        var sessionOpen = true

        override suspend fun runDownload(siteId: Long, workGeneration: String, onStarted: suspend () -> Unit): SiteDownloadAttempt =
            lock.withLock {
                onStarted()
                SiteDownloadAttempt.Finished(transfer(siteId))
            }

        private suspend fun transfer(siteId: Long): DownloadEvent {
            progress.value = DownloadProgress(siteId, DownloadStage.DEVICES, 10, 100)
            delay(6 * 60_000L)
            progress.value = DownloadProgress(siteId, DownloadStage.CABLES, 50, 100)
            delay(5 * 60_000L)
            return DownloadEvent.Completed(siteId, 1_000)
        }

        override fun downloadProgress(siteId: Long): Flow<DownloadProgress?> = progress

        override fun cancelDownload(siteId: Long): Boolean {
            if (!sessionOpen) return false
            cancelled += siteId
            return true
        }
    }

    /** Records what the worker asks to show as its foreground service. */
    private class RecordingUpdater : ForegroundUpdater {
        val infos = CopyOnWriteArrayList<ForegroundInfo>()

        override fun setForegroundAsync(context: Context, id: UUID, info: ForegroundInfo): ListenableFuture<Void> {
            infos += info
            return Done
        }
    }

    private object Done : ListenableFuture<Void> {
        override fun addListener(listener: Runnable, executor: Executor) = executor.execute(listener)
        override fun cancel(mayInterruptIfRunning: Boolean) = false
        override fun isCancelled() = false
        override fun isDone() = true
        override fun get(): Void? = null
        override fun get(timeout: Long, unit: TimeUnit): Void? = null
    }

    @Test fun aDownloadLongerThanTenMinutesRunsInTheForegroundAndSucceeds() = runTest {
        val context = ApplicationProvider.getApplicationContext<HostApp>()
        val updater = RecordingUpdater()
        val worker = TestListenableWorkerBuilder<QueuedSiteDownloadWorker>(context)
            .setTags(listOf(DownloadQueue.siteTag(7)))
            .setInputData(workDataOf(SiteDownloadWorker.KEY_SESSION_GENERATION to SessionGeneration.create().value))
            .setForegroundUpdater(updater)
            .build()
        val result = worker.doWork()
        assertEquals(ListenableWorker.Result.success(), result)
        assertTrue("ran for ${currentTime} ms", currentTime > 10 * 60_000L)
        // Promoted before the transfer, then updated with the stages.
        assertTrue(updater.infos.size >= 2)
        val first = updater.infos.first()
        assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC, first.foregroundServiceType)
        assertEquals(DownloadNotifications.notificationId(7), first.notificationId)
        val notification = first.notification
        assertEquals(DownloadNotifications.CHANNEL_ID, notification.channelId)
        assertEquals(listOf("Cancel"), notification.actions.map { it.title.toString() })
        val texts = updater.infos.map { it.notification.extras.getCharSequence("android.text").toString() }
        assertTrue(texts.toString(), texts.any { it.startsWith("Step 4 of") } && texts.any { it.startsWith("Step 8 of") })

        // The Cancel action goes to the repository (which keeps the copy and reports Cancelled).
        DownloadCancelReceiver().onReceive(context, android.content.Intent().putExtra(SiteDownloadWorker.KEY_SITE_ID, 7L))
        assertEquals(listOf(7L), context.cancelled)
        assertEquals(NotificationCompat.VISIBILITY_PRIVATE, notification.visibility)
    }

    @Test fun cancelBeforeTheSessionIsReadyCancelsTheJobByName() {
        val context = ApplicationProvider.getApplicationContext<HostApp>()
        WorkManagerTestInitHelper.initializeTestWorkManager(context, Configuration.Builder().setExecutor(SynchronousExecutor()).build())
        val generation = SessionGeneration.create()
        val name = SiteDownloadWorker.uniqueName(7, generation)
        val request = OneTimeWorkRequestBuilder<SiteDownloadWorker>()
            .setConstraints(offlineDownloadConstraints(wifiOnly = true)) // stays enqueued in the test
            .build()
        val workManager = WorkManager.getInstance(context)
        workManager.enqueueUniqueWork(name, ExistingWorkPolicy.KEEP, request).result.get()
        context.sessionOpen = false
        try {
            DownloadCancelReceiver().onReceive(context, Intent()
                .putExtra(SiteDownloadWorker.KEY_SITE_ID, 7L)
                .putExtra(SiteDownloadWorker.KEY_SESSION_GENERATION, generation.value))
        } finally {
            context.sessionOpen = true
        }
        assertTrue(context.cancelled.isEmpty())
        assertEquals(listOf(WorkInfo.State.CANCELLED), workManager.getWorkInfosForUniqueWork(name).get().map { it.state })
    }
}
