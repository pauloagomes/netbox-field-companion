package br.com.fieldcompanion.data.local

import br.com.fieldcompanion.data.model.DeviceFilters
import br.com.fieldcompanion.data.model.DeviceListItem
import br.com.fieldcompanion.data.model.DeviceRole
import br.com.fieldcompanion.data.model.DownloadedSite
import br.com.fieldcompanion.data.model.FloorPlan
import br.com.fieldcompanion.data.model.Page
import br.com.fieldcompanion.data.model.Site
import br.com.fieldcompanion.data.model.SiteDownload
import br.com.fieldcompanion.data.model.WorkItem

/**
 * The phone's private, encrypted store (RFC §8.1, FR-10 to FR-13): the work list and the sites
 * downloaded for offline use. Production: Room + SQLCipher (`RoomLocalStore` in `:app`).
 *
 * Every implementation must pass `LocalStoreContractTest` (core test fixtures).
 */
interface LocalStore : SiteConnections {

    /** The work list in its saved order, each entry with its snapshot. */
    suspend fun workList(): List<WorkItem>

    /** Replaces the whole work list (order is kept). */
    suspend fun saveWorkList(items: List<WorkItem>)

    /** Sites saved on the phone and the time of their last complete download, by site id. */
    suspend fun downloads(): List<SiteDownload>

    /** The saved copy of a site, in [SiteSnapshot.normalized] order; null if not downloaded. */
    suspend fun site(siteId: Long): SiteSnapshot?

    /*
     * Light reads for the offline screens. They never load a whole snapshot, so a repository can
     * answer lists from the store and read one site's copy only when a screen needs it.
     */

    /** The downloaded sites (name and area), ordered by id. */
    suspend fun sites(): List<Site>

    /** Roles of the downloaded devices, once per role id, ordered by name (then id). */
    suspend fun deviceRoles(): List<DeviceRole>

    /**
     * Floor plans of every downloaded site, ordered by id, once per id: a plan in two copies comes
     * from the most recently synced one, the same copy [siteOf] gives for [StoredObject.FLOOR_PLAN].
     */
    suspend fun floorPlans(): List<FloorPlan>

    /** Paths of every plan background file the saved copies refer to (for cleaning up orphans). */
    suspend fun backgroundFiles(): Set<String>

    /** The downloaded site that holds the object [id] of [kind]; null when no saved copy has it. */
    suspend fun siteOf(kind: StoredObject, id: Long): Long?

    /**
     * Saves [snapshot] in place of the site's previous copy, atomically: either the whole new copy
     * is stored, or (on any error, including an invalid snapshot) the previous copy and its sync
     * time stay untouched. Other sites are not affected.
     */
    suspend fun replaceSite(snapshot: SiteSnapshot)

    /**
     * Starts writing a full copy of [siteId] in batches (issue #4). Nothing is visible to reads until
     * [SiteStaging.commit], which replaces the previous copy atomically, like [replaceSite]. Leftover
     * rows of an earlier unfinished staging of the site are dropped first.
     */
    suspend fun stageSite(siteId: Long): SiteStaging

    /** Deletes a site's copy, including its background images. The work list is not touched. */
    suspend fun removeSite(siteId: Long)

    /**
     * Saved sites with their size on the phone and object counts, ordered by name. Counts are read
     * with COUNT queries, never by loading a snapshot.
     */
    suspend fun downloadedSites(): List<DownloadedSite>

    /** Free space for new copies in bytes, or null when the platform can't tell. */
    suspend fun freeBytes(): Long? = null

    /**
     * Offline search over the downloaded sites. Same rules as `FieldRepository.searchDevices`:
     * case-insensitive substring of the name or asset tag, or substring of the primary IP or any
     * [SiteSnapshot.searchIps]; optional role and site filters; ordered by name (then id); each
     * device once. A blank query with no filter returns an empty page.
     */
    suspend fun searchDevices(query: String, filters: DeviceFilters, limit: Int, offset: Int): Page<DeviceListItem>

    /** Sign-out: deletes the work list, every site, the background images and the encryption key. */
    suspend fun clearAll()
}

/** Objects [LocalStore.siteOf] can locate. Ids are only unique within a kind. */
enum class StoredObject { DEVICE, RACK, FLOOR_PLAN }
