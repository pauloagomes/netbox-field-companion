package br.com.fieldcompanion.data

import br.com.fieldcompanion.data.model.DownloadEvent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Runs a site download now, in the caller's coroutine. Implemented by the repository; called by the
 * background job (`SiteDownloadWorker` on Android) or by the default in-process scheduler.
 * The result is reported on [FieldRepository.downloadEvents], never thrown.
 */
interface SiteDownloadRunner {
    /**
     * Runs the download and returns its outcome (also emitted on `downloadEvents`). [onStarted] runs
     * once the download holds the repository's download lock, before any transfer: a background job
     * shows its foreground notification only then, not while it waits behind other sites.
     */
    suspend fun runDownload(siteId: Long, onStarted: suspend () -> Unit = {}): DownloadEvent
}

/** How a background job should end for a download outcome. */
enum class JobResult { SUCCESS, FAILURE }

/**
 * [DownloadEvent.Completed] → success; [DownloadEvent.Failed] (any error, 401 included) or a job the
 * session refused (null) → failure. Never a retry: a failed download is retried only when the user
 * taps Refresh, so a rejected token is not hammered in the background.
 */
fun jobResultOf(event: DownloadEvent?): JobResult =
    if (event is DownloadEvent.Completed) JobResult.SUCCESS else JobResult.FAILURE

/**
 * Where [FieldRepository.startDownload] hands the work over. Production: WorkManager, so the
 * download survives leaving the screen and the process. Scheduling the same site twice while it is
 * pending must not start a second download.
 */
enum class DownloadJobState { QUEUED, WAITING_FOR_WIFI, RUNNING }

internal val noScheduledDownloads: StateFlow<Map<Long, DownloadJobState>?> = MutableStateFlow(emptyMap())

fun interface DownloadScheduler {
    /** Active jobs for this session, or null until the durable queue has been read. */
    val activeJobs: StateFlow<Map<Long, DownloadJobState>?> get() = noScheduledDownloads

    fun schedule(siteId: Long)

    /** Refresh these sites as one request when the scheduler supports batches. */
    fun scheduleAll(siteIds: List<Long>) = siteIds.forEach(::schedule)

    /** Also look for these sites' jobs by unique name (jobs scheduled before [activeJobs] could list them). */
    fun watch(siteIds: Collection<Long>) {}

    /** Cancels the site's pending or running job (FieldRepository.cancelDownload). */
    suspend fun cancel(siteId: Long) {}
}
