package br.com.fieldcompanion.data

import br.com.fieldcompanion.data.model.DownloadEstimate
import br.com.fieldcompanion.data.model.SiteCounts

/**
 * Turns object counts into a [DownloadEstimate]. The byte figures are the stored size per object
 * (row plus indexes in the encrypted database), measured on sample copies and rounded up; time
 * assumes [millisPerRequest] per page, which is slow on purpose (mobile network, NetBox counting).
 */
object DownloadEstimates {
    /** Lists read per download besides the per-object pages (site, counts, device types…). */
    private const val FIXED_REQUESTS = 6

    private const val BYTES_PER_DEVICE = 600L
    private const val BYTES_PER_RACK = 200L
    private const val BYTES_PER_PORT = 350L
    private const val BYTES_PER_CABLE = 300L
    private const val BYTES_PER_IP = 120L
    private const val BYTES_PER_LOCATION = 200L
    private const val BYTES_PER_PLAN = 400L
    private const val BYTES_PER_TILE = 250L

    fun estimate(
        siteId: Long,
        counts: SiteCounts,
        pageSize: Int,
        freeBytes: Long? = null,
        millisPerRequest: Long = 800,
        /**
         * Upper bound per plan background (the largest image the download accepts): their real
         * size is only known when downloaded, so the estimate counts each plan at this bound.
         */
        maxBackgroundBytes: Long = 0,
    ): DownloadEstimate {
        require(maxBackgroundBytes >= 0)
        require(pageSize > 0)
        fun pages(n: Int) = (n + pageSize - 1) / pageSize
        val requests = FIXED_REQUESTS + listOf(
            counts.devices, counts.racks, counts.interfaces, counts.frontPorts, counts.rearPorts,
            counts.cables, counts.ipAddresses, counts.locations, counts.floorPlans, counts.tiles,
        ).sumOf(::pages)
        val bytes = counts.devices * BYTES_PER_DEVICE + counts.racks * BYTES_PER_RACK + counts.ports * BYTES_PER_PORT +
            counts.cables * BYTES_PER_CABLE + counts.ipAddresses * BYTES_PER_IP + counts.locations * BYTES_PER_LOCATION +
            counts.floorPlans * BYTES_PER_PLAN + counts.tiles * BYTES_PER_TILE +
            counts.floorPlans * maxBackgroundBytes
        return DownloadEstimate(siteId, counts, requests, bytes, requests * millisPerRequest, freeBytes)
    }
}
