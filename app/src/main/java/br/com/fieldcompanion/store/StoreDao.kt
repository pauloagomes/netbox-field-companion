package br.com.fieldcompanion.store

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import br.com.fieldcompanion.data.local.InconsistentSiteCopy

/** All SQL of the local store. Transactions make site replacement and work-list saves atomic. */
@Dao
internal abstract class StoreDao {

    /* ---------- work list ---------- */

    @Query("SELECT * FROM work_items ORDER BY sort_order")
    abstract suspend fun workItems(): List<WorkItemEntity>

    @Query("DELETE FROM work_items")
    abstract suspend fun deleteWorkItems()

    @Insert
    abstract suspend fun insertWorkItems(items: List<WorkItemEntity>)

    @Transaction
    open suspend fun replaceWorkList(items: List<WorkItemEntity>) {
        deleteWorkItems()
        insertWorkItems(items)
    }

    /* ---------- sites ---------- */

    @Query("SELECT * FROM sites ORDER BY id")
    abstract suspend fun sites(): List<SiteEntity>

    @Query("SELECT * FROM sites WHERE id = :siteId")
    abstract suspend fun site(siteId: Long): SiteEntity?

    @Query("SELECT * FROM sites WHERE id IN (:ids)")
    abstract suspend fun sitesById(ids: List<Long>): List<SiteEntity>

    /* Light reads: lists and lookups without loading a whole site. */

    @Query("SELECT DISTINCT role_id, role_slug, role_name FROM devices ORDER BY role_name, role_id")
    abstract suspend fun deviceRoles(): List<RoleRow>

    // One row per plan id, from the copy siteOfFloorPlan picks (latest sync, then higher site id).
    @Query(
        """
        SELECT * FROM floor_plans p
        WHERE NOT EXISTS (
            SELECT 1 FROM floor_plans o JOIN sites so ON so.id = o.site_id JOIN sites sp ON sp.id = p.site_id
            WHERE o.id = p.id AND o.site_id <> p.site_id
              AND (so.synced_at > sp.synced_at OR (so.synced_at = sp.synced_at AND o.site_id > p.site_id)))
        ORDER BY id
        """
    )
    abstract suspend fun allFloorPlans(): List<FloorPlanEntity>

    @Query("SELECT background_file FROM floor_plans WHERE background_file IS NOT NULL")
    abstract suspend fun allBackgroundFiles(): List<String>

    @Query("SELECT t.site_id FROM devices t JOIN sites s ON s.id = t.site_id WHERE t.id = :id ORDER BY s.synced_at DESC, t.site_id DESC LIMIT 1")
    abstract suspend fun siteOfDevice(id: Long): Long?

    @Query("SELECT t.site_id FROM racks t JOIN sites s ON s.id = t.site_id WHERE t.id = :id ORDER BY s.synced_at DESC, t.site_id DESC LIMIT 1")
    abstract suspend fun siteOfRack(id: Long): Long?

    @Query("SELECT t.site_id FROM floor_plans t JOIN sites s ON s.id = t.site_id WHERE t.id = :id ORDER BY s.synced_at DESC, t.site_id DESC LIMIT 1")
    abstract suspend fun siteOfFloorPlan(id: Long): Long?

    @Query("SELECT * FROM devices WHERE site_id = :siteId ORDER BY id")
    abstract suspend fun devicesOf(siteId: Long): List<DeviceEntity>

    @Query("SELECT * FROM device_ips WHERE site_id = :siteId ORDER BY device_id, ip")
    abstract suspend fun ipsOf(siteId: Long): List<DeviceIpEntity>

    @Query("SELECT * FROM racks WHERE site_id = :siteId ORDER BY id")
    abstract suspend fun racksOf(siteId: Long): List<RackEntity>

    @Query("SELECT * FROM racks WHERE id IN (:ids)")
    abstract suspend fun racksById(ids: List<Long>): List<RackEntity>

    @Query("SELECT * FROM floor_plans WHERE site_id = :siteId ORDER BY id")
    abstract suspend fun floorPlansOf(siteId: Long): List<FloorPlanEntity>

    @Query("SELECT * FROM floor_plans WHERE id IN (:ids)")
    abstract suspend fun floorPlansById(ids: List<Long>): List<FloorPlanEntity>

    @Query("SELECT * FROM tiles WHERE site_id = :siteId ORDER BY id")
    abstract suspend fun tilesOf(siteId: Long): List<TileEntity>

    /** A device's own tile (for "On the … floor plan" in lists). */
    @Query("SELECT * FROM tiles WHERE target_kind = 'device' AND target_id IN (:deviceIds) ORDER BY id")
    abstract suspend fun deviceTiles(deviceIds: List<Long>): List<TileEntity>

    @Query("SELECT background_file FROM floor_plans WHERE site_id = :siteId AND background_file IS NOT NULL")
    abstract suspend fun backgroundFilesOf(siteId: Long): List<String>

    /** Object counts per saved site, for the management screen (no snapshot is loaded). */
    @Query(
        """
        SELECT s.id AS siteId,
            (SELECT COUNT(*) FROM devices d WHERE d.site_id = s.id) AS devices,
            (SELECT COUNT(*) FROM racks r WHERE r.site_id = s.id) AS racks,
            (SELECT COUNT(*) FROM devices d WHERE d.site_id = s.id AND d.primary_ip IS NOT NULL)
                + (SELECT COUNT(*) FROM device_ips i WHERE i.site_id = s.id) AS ipAddresses,
            (SELECT COUNT(*) FROM floor_plans p WHERE p.site_id = s.id) AS floorPlans,
            (SELECT COUNT(*) FROM tiles t WHERE t.site_id = s.id) AS tiles,
            (SELECT COUNT(*) FROM locations l WHERE l.site_id = s.id) AS locations,
            (SELECT COUNT(*) FROM ports x WHERE x.site_id = s.id AND x.kind = 'INTERFACE') AS interfaces,
            (SELECT COUNT(*) FROM ports x WHERE x.site_id = s.id AND x.kind = 'FRONT_PORT') AS frontPorts,
            (SELECT COUNT(*) FROM ports x WHERE x.site_id = s.id AND x.kind = 'REAR_PORT') AS rearPorts,
            (SELECT COUNT(*) FROM cables c WHERE c.site_id = s.id) AS cables,
            (SELECT COUNT(*) FROM ip_addresses a WHERE a.site_id = s.id) AS addresses
        FROM sites s
        """,
    )
    abstract suspend fun siteCounts(): List<SiteCountRow>

    @Insert abstract suspend fun insertSite(site: SiteEntity)
    @Insert abstract suspend fun insertDevices(rows: List<DeviceEntity>)
    @Insert abstract suspend fun insertIps(rows: List<DeviceIpEntity>)
    @Insert abstract suspend fun insertRacks(rows: List<RackEntity>)
    @Insert abstract suspend fun insertFloorPlans(rows: List<FloorPlanEntity>)
    @Insert abstract suspend fun insertTiles(rows: List<TileEntity>)

    @Query("DELETE FROM sites WHERE id = :siteId") abstract suspend fun deleteSiteRow(siteId: Long)
    @Query("DELETE FROM devices WHERE site_id = :siteId") abstract suspend fun deleteDevices(siteId: Long)
    @Query("DELETE FROM device_ips WHERE site_id = :siteId") abstract suspend fun deleteIps(siteId: Long)
    @Query("DELETE FROM racks WHERE site_id = :siteId") abstract suspend fun deleteRacks(siteId: Long)
    @Query("DELETE FROM floor_plans WHERE site_id = :siteId") abstract suspend fun deleteFloorPlans(siteId: Long)
    @Query("DELETE FROM tiles WHERE site_id = :siteId") abstract suspend fun deleteTiles(siteId: Long)

    @Insert abstract suspend fun insertLocations(rows: List<LocationEntity>)

    @Query("DELETE FROM locations WHERE site_id = :siteId") abstract suspend fun deleteLocations(siteId: Long)
    @Query("DELETE FROM ports WHERE site_id = :siteId") abstract suspend fun deletePorts(siteId: Long)
    @Query("DELETE FROM cables WHERE site_id = :siteId") abstract suspend fun deleteCables(siteId: Long)
    @Query("DELETE FROM cable_terminations WHERE site_id = :siteId") abstract suspend fun deleteTerminations(siteId: Long)
    @Query("DELETE FROM port_mappings WHERE site_id = :siteId") abstract suspend fun deleteMappings(siteId: Long)
    @Query("DELETE FROM ip_addresses WHERE site_id = :siteId") abstract suspend fun deleteAddresses(siteId: Long)

    /** The connection rows of [siteId] (a saved copy, or -siteId for its staging). */
    @Transaction
    open suspend fun deleteConnections(siteId: Long) {
        deletePorts(siteId)
        deleteCables(siteId)
        deleteTerminations(siteId)
        deleteMappings(siteId)
        deleteAddresses(siteId)
    }

    @Transaction
    open suspend fun deleteSite(siteId: Long) {
        deleteTiles(siteId)
        deleteFloorPlans(siteId)
        deleteRacks(siteId)
        deleteIps(siteId)
        deleteDevices(siteId)
        deleteLocations(siteId)
        deleteConnections(siteId)
        deleteSiteRow(siteId)
    }

    /** Every staging leftover (negative site ids): an unfinished download or a killed process. */
    @Query("DELETE FROM ports WHERE site_id < 0") abstract suspend fun dropStagedPorts()
    @Query("DELETE FROM cables WHERE site_id < 0") abstract suspend fun dropStagedCables()
    @Query("DELETE FROM cable_terminations WHERE site_id < 0") abstract suspend fun dropStagedTerminations()
    @Query("DELETE FROM port_mappings WHERE site_id < 0") abstract suspend fun dropStagedMappings()
    @Query("DELETE FROM ip_addresses WHERE site_id < 0") abstract suspend fun dropStagedAddresses()

    @Transaction
    open suspend fun dropAllStaging() {
        dropStagedPorts()
        dropStagedCables()
        dropStagedTerminations()
        dropStagedMappings()
        dropStagedAddresses()
    }

    /**
     * Swaps a site's copy in one transaction: if any insert fails (constraint, disk full, process
     * killed), SQLite rolls back and the previous copy and its sync time stay.
     */
    @Transaction
    open suspend fun replaceSite(rows: SiteRows) = replaceSiteRows(rows, afterDelete = null)

    @Transaction
    internal open suspend fun replaceSiteForTest(rows: SiteRows, afterDelete: suspend () -> Unit) =
        replaceSiteRows(rows, afterDelete)

    private suspend fun replaceSiteRows(rows: SiteRows, afterDelete: (suspend () -> Unit)?) {
        deleteSite(rows.site.id)
        afterDelete?.invoke()
        insertSite(rows.site)
        insertDevices(rows.devices)
        insertIps(rows.ips)
        insertRacks(rows.racks)
        insertFloorPlans(rows.floorPlans)
        insertTiles(rows.tiles)
        insertLocations(rows.locations)
    }

    @Transaction
    open suspend fun loadSite(siteId: Long): SiteRows? {
        val site = site(siteId) ?: return null
        return SiteRows(site, devicesOf(siteId), ipsOf(siteId), racksOf(siteId), floorPlansOf(siteId), tilesOf(siteId), locationsOf(siteId))
    }

    @Query("SELECT * FROM locations WHERE site_id = :siteId ORDER BY id")
    abstract suspend fun locationsOf(siteId: Long): List<LocationEntity>

    /* ---------- staging and connections (schema 3) ---------- */

    // A page can repeat a row when NetBox's list shifts between pages: the later one wins.
    @Insert(onConflict = OnConflictStrategy.REPLACE) abstract suspend fun stagePorts(rows: List<PortEntity>)
    @Insert(onConflict = OnConflictStrategy.REPLACE) abstract suspend fun stageCables(rows: List<CableEntity>)
    @Insert(onConflict = OnConflictStrategy.REPLACE) abstract suspend fun stageTerminations(rows: List<CableTerminationEntity>)
    @Insert(onConflict = OnConflictStrategy.REPLACE) abstract suspend fun stageMappings(rows: List<PortMappingEntity>)
    @Insert(onConflict = OnConflictStrategy.REPLACE) abstract suspend fun stageAddresses(rows: List<IpAddressEntity>)

    @Transaction
    open suspend fun stageCablesWithEnds(cables: List<CableEntity>, ends: List<CableTerminationEntity>) {
        stageCables(cables)
        stageTerminations(ends)
    }

    @Query("UPDATE ports SET site_id = :siteId WHERE site_id = :staged") abstract suspend fun publishPorts(staged: Long, siteId: Long)
    @Query("UPDATE cables SET site_id = :siteId WHERE site_id = :staged") abstract suspend fun publishCables(staged: Long, siteId: Long)
    @Query("UPDATE cable_terminations SET site_id = :siteId WHERE site_id = :staged") abstract suspend fun publishTerminations(staged: Long, siteId: Long)
    @Query("UPDATE port_mappings SET site_id = :siteId WHERE site_id = :staged") abstract suspend fun publishMappings(staged: Long, siteId: Long)
    @Query("UPDATE ip_addresses SET site_id = :siteId WHERE site_id = :staged") abstract suspend fun publishAddresses(staged: Long, siteId: Long)

    /**
     * Staged rows that don't fit the copy being committed (see validateConnections), checked after
     * the snapshot rows are written in the same transaction: no id list is bound, so a large site
     * never exceeds SQLite's 999 parameters (API 26).
     */
    @Query(
        """
        SELECT (SELECT COUNT(*) FROM ports p WHERE p.site_id = :staged
                    AND p.device_id NOT IN (SELECT d.id FROM devices d WHERE d.site_id = :siteId))
             + (SELECT COUNT(*) FROM ip_addresses a WHERE a.site_id = :staged
                    AND a.device_id NOT IN (SELECT d.id FROM devices d WHERE d.site_id = :siteId))
             + (SELECT COUNT(*) FROM port_mappings m WHERE m.site_id = :staged AND (
                    NOT EXISTS (SELECT 1 FROM ports f WHERE f.site_id = :staged AND f.kind = 'FRONT_PORT' AND f.id = m.front_port_id)
                 OR NOT EXISTS (SELECT 1 FROM ports r WHERE r.site_id = :staged AND r.kind = 'REAR_PORT' AND r.id = m.rear_port_id)))
        """,
    )
    abstract suspend fun stagedMisfits(staged: Long, siteId: Long): Int

    /**
     * The swap of a full copy: the previous copy and its connections go, the snapshot rows are
     * written and the staged connections move to the real site id, all in one transaction.
     */
    @Transaction
    open suspend fun commitStaged(rows: SiteRows, staged: Long) {
        replaceSite(rows)
        val siteId = rows.site.id
        // Throwing here rolls the whole transaction back: the previous copy stays.
        if (stagedMisfits(staged, siteId) > 0) throw InconsistentSiteCopy("Staged connections don't fit site $siteId")
        publishPorts(staged, siteId)
        publishCables(staged, siteId)
        publishTerminations(staged, siteId)
        publishMappings(staged, siteId)
        publishAddresses(staged, siteId)
        deriveSearchIps(siteId)
    }

    /** The search IPs of a full copy: the host part of every staged IP (the download keeps none in memory). */
    @Query(
        """
        INSERT OR IGNORE INTO device_ips (device_id, ip, site_id)
        SELECT device_id, CASE WHEN instr(address, '/') > 0 THEN substr(address, 1, instr(address, '/') - 1) ELSE address END, site_id
        FROM ip_addresses WHERE site_id = :siteId
        """,
    )
    abstract suspend fun deriveSearchIps(siteId: Long)

    @Query("SELECT * FROM ports WHERE site_id = :siteId AND device_id = :deviceId")
    abstract suspend fun portsOf(siteId: Long, deviceId: Long): List<PortEntity>

    @Query("SELECT * FROM ports WHERE site_id = :siteId AND kind = :kind AND id = :id")
    abstract suspend fun port(siteId: Long, kind: String, id: Long): PortEntity?

    @Query("SELECT * FROM cables WHERE site_id = :siteId AND id = :id")
    abstract suspend fun cable(siteId: Long, id: Long): CableEntity?

    @Query("SELECT * FROM cable_terminations WHERE site_id = :siteId AND cable_id = :cableId ORDER BY cable_end, object_id")
    abstract suspend fun terminations(siteId: Long, cableId: Long): List<CableTerminationEntity>

    @Query("SELECT * FROM port_mappings WHERE site_id = :siteId AND front_port_id = :id ORDER BY front_position")
    abstract suspend fun mappingsOfFront(siteId: Long, id: Long): List<PortMappingEntity>

    @Query("SELECT * FROM port_mappings WHERE site_id = :siteId AND rear_port_id = :id ORDER BY rear_position")
    abstract suspend fun mappingsOfRear(siteId: Long, id: Long): List<PortMappingEntity>

    @Query("SELECT * FROM ip_addresses WHERE site_id = :siteId AND device_id = :deviceId ORDER BY id")
    abstract suspend fun addressesOf(siteId: Long, deviceId: Long): List<IpAddressEntity>

    @Query("SELECT full_copy FROM sites WHERE id = :siteId")
    abstract suspend fun fullCopy(siteId: Long): Boolean?

    /* ---------- offline search ---------- */

    // :q is already lower-case with %, _ and \ escaped; LIKE is case-insensitive for ASCII.
    // A device saved in two copies (it moved site) is listed once, from the most recent copy.
    @Query(
        """
        SELECT * FROM devices d
        WHERE (:roleId IS NULL OR d.role_id = :roleId)
          AND (:siteId IS NULL OR d.site_id = :siteId)
          AND (:q = '' OR d.name LIKE '%' || :q || '%' ESCAPE '\'
               OR d.asset_tag LIKE '%' || :q || '%' ESCAPE '\'
               OR d.primary_ip LIKE '%' || :q || '%' ESCAPE '\'
               OR d.id IN (SELECT i.device_id FROM device_ips i WHERE i.site_id = d.site_id AND i.ip LIKE '%' || :q || '%' ESCAPE '\'))
          AND NOT EXISTS (
               SELECT 1 FROM devices o JOIN sites so ON so.id = o.site_id JOIN sites sd ON sd.id = d.site_id
               WHERE o.id = d.id AND o.site_id <> d.site_id
                 AND (so.synced_at > sd.synced_at OR (so.synced_at = sd.synced_at AND o.site_id > d.site_id)))
        ORDER BY d.name COLLATE NOCASE, d.id
        LIMIT :limit OFFSET :offset
        """
    )
    abstract suspend fun search(q: String, roleId: Long?, siteId: Long?, limit: Int, offset: Int): List<DeviceEntity>

    @Query(
        """
        SELECT COUNT(*) FROM devices d
        WHERE (:roleId IS NULL OR d.role_id = :roleId)
          AND (:siteId IS NULL OR d.site_id = :siteId)
          AND (:q = '' OR d.name LIKE '%' || :q || '%' ESCAPE '\'
               OR d.asset_tag LIKE '%' || :q || '%' ESCAPE '\'
               OR d.primary_ip LIKE '%' || :q || '%' ESCAPE '\'
               OR d.id IN (SELECT i.device_id FROM device_ips i WHERE i.site_id = d.site_id AND i.ip LIKE '%' || :q || '%' ESCAPE '\'))
          AND NOT EXISTS (
               SELECT 1 FROM devices o JOIN sites so ON so.id = o.site_id JOIN sites sd ON sd.id = d.site_id
               WHERE o.id = d.id AND o.site_id <> d.site_id
                 AND (so.synced_at > sd.synced_at OR (so.synced_at = sd.synced_at AND o.site_id > d.site_id)))
        """
    )
    abstract suspend fun searchCount(q: String, roleId: Long?, siteId: Long?): Int

    /** One page and its total, plus the names the result rows show, read in one transaction. */
    @Transaction
    open suspend fun searchPage(q: String, roleId: Long?, siteId: Long?, limit: Int, offset: Int): SearchRows {
        val devices = search(q, roleId, siteId, limit, offset)
        val total = searchCount(q, roleId, siteId)
        if (devices.isEmpty()) return SearchRows(devices, total, emptyList(), emptyList(), emptyList(), emptyList())
        val tiles = deviceTiles(devices.map { it.id })
        return SearchRows(
            devices = devices,
            total = total,
            sites = sitesById(devices.map { it.siteId }.distinct()),
            racks = racksById(devices.mapNotNull { it.rackId }.distinct()),
            deviceTiles = tiles,
            floorPlans = if (tiles.isEmpty()) emptyList() else floorPlansById(tiles.map { it.floorPlanId }.distinct()),
        )
    }
}

/** A device role as stored on each device row. */
data class RoleRow(
    @ColumnInfo(name = "role_id") val id: Long,
    @ColumnInfo(name = "role_slug") val slug: String,
    @ColumnInfo(name = "role_name") val name: String,
)

data class SearchRows(
    val devices: List<DeviceEntity>,
    val total: Int,
    val sites: List<SiteEntity>,
    val racks: List<RackEntity>,
    val deviceTiles: List<TileEntity>,
    val floorPlans: List<FloorPlanEntity>,
)

/** One site's rows, as written and read in a single transaction. */
data class SiteRows(
    val site: SiteEntity,
    val devices: List<DeviceEntity>,
    val ips: List<DeviceIpEntity>,
    val racks: List<RackEntity>,
    val floorPlans: List<FloorPlanEntity>,
    val tiles: List<TileEntity>,
    val locations: List<LocationEntity> = emptyList(),
)

data class SiteCountRow(
    val siteId: Long,
    val devices: Int,
    val racks: Int,
    val ipAddresses: Int,
    val floorPlans: Int,
    val tiles: Int,
    val locations: Int,
    val interfaces: Int,
    val frontPorts: Int,
    val rearPorts: Int,
    val cables: Int,
    /** IP rows of a full copy (every IP of each device); 0 for older copies. */
    val addresses: Int,
)
