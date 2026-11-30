package br.com.fieldcompanion.work

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.NetworkType
import androidx.work.workDataOf
import androidx.work.WorkManager
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import br.com.fieldcompanion.data.DownloadJobState
import br.com.fieldcompanion.data.local.SessionGeneration
import br.com.fieldcompanion.store.OfflineDownloadPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The Offline sites screen reads queued downloads from WorkManager, not from memory: a job that
 * waits for Wi-Fi when the process dies must still show up, and be cancellable, when the app opens
 * again. A new scheduler instance stands in for the restarted process.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class WorkManagerDownloadSchedulerTest {
    private val context get() = ApplicationProvider.getApplicationContext<Application>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val generation = SessionGeneration.create()

    @Before fun setUp() {
        val config = Configuration.Builder().setExecutor(SynchronousExecutor()).build()
        WorkManagerTestInitHelper.initializeTestWorkManager(context, config)
        OfflineDownloadPreferences(context).wifiOnly = true
    }

    @After fun tearDown() {
        scope.cancel()
        OfflineDownloadPreferences(context).wifiOnly = false
    }

    private fun scheduler(unmetered: Boolean, session: SessionGeneration = generation) =
        WorkManagerDownloadScheduler(context, session, scope, MutableStateFlow(unmetered))

    private fun WorkManagerDownloadScheduler.awaitJobs(expected: Map<Long, DownloadJobState>) = runBlocking {
        // Event driven: activeJobs emits from WorkManager's database, so no wall-clock deadline.
        activeJobs.first { it == expected }
    }

    @Test fun aJobWaitingForWifiSurvivesARestartAndCanBeCancelled() = runBlocking {
        scheduler(unmetered = false).schedule(7)

        val restarted = scheduler(unmetered = false)
        restarted.awaitJobs(mapOf(7L to DownloadJobState.WAITING_FOR_WIFI))

        restarted.cancel(7)
        restarted.awaitJobs(emptyMap())
        val infos = WorkManager.getInstance(context).getWorkInfosForUniqueWork(DownloadQueue.chainName(generation)).get()
        assertEquals(androidx.work.NetworkType.NOT_REQUIRED, infos.single().constraints.requiredNetworkType)
    }

    @Test fun onWifiTheSameJobIsQueued() {
        scheduler(unmetered = true).apply {
            schedule(3)
            awaitJobs(mapOf(3L to DownloadJobState.QUEUED))
        }
    }

    @Test fun aJobFromAnOlderVersionIsFoundByItsUniqueName() {
        // Before session and site tags, a job had only the generic tag and its unique name.
        val old = OneTimeWorkRequestBuilder<SiteDownloadWorker>()
            .setInputData(workDataOf(SiteDownloadWorker.KEY_SITE_ID to 9L, SiteDownloadWorker.KEY_SESSION_GENERATION to generation.value))
            .setConstraints(offlineDownloadConstraints(wifiOnly = true))
            .addTag(SiteDownloadWorker.TAG)
            .build()
        WorkManager.getInstance(context)
            .enqueueUniqueWork(SiteDownloadWorker.uniqueName(9, generation), ExistingWorkPolicy.KEEP, old).result.get()

        val restarted = scheduler(unmetered = false)
        restarted.awaitJobs(emptyMap())
        restarted.watch(listOf(8L, 9L))
        restarted.awaitJobs(mapOf(9L to DownloadJobState.WAITING_FOR_WIFI))
        val migrated = WorkManager.getInstance(context).getWorkInfosForUniqueWork(SiteDownloadWorker.uniqueName(9, generation)).get().single()
        assertEquals(NetworkType.UNMETERED, migrated.constraints.requiredNetworkType)
        assertEquals(listOf(9L), DownloadQueue.siteIds(migrated.tags))

        runBlocking { restarted.cancel(9) }
        restarted.awaitJobs(emptyMap())
    }

    @Test fun jobsOfAnotherSessionAreNotShown() {
        scheduler(unmetered = false, session = SessionGeneration.create()).schedule(5)
        scheduler(unmetered = false).awaitJobs(emptyMap())
    }
}
