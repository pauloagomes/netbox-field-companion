package br.com.fieldcompanion.data

import br.com.fieldcompanion.data.fake.FakeData
import br.com.fieldcompanion.data.fake.FakeFieldRepository
import br.com.fieldcompanion.data.model.DeviceFilters
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** searchDevices is paged and never returns the whole inventory for an empty search. */
class SearchPagingTest {

    private val hqOnly = DeviceFilters(siteId = FakeData.HQ)

    @Test fun `blank query without filters returns an empty page`() = runTest {
        val page = FakeFieldRepository().searchDevices("  ", DeviceFilters(), limit = 25, offset = 0)
        assertTrue(page.items.isEmpty())
        assertEquals(0, page.total)
        assertFalse(page.hasMore)
    }

    @Test fun `pages walk the results without gaps or repeats`() = runTest {
        val r = FakeFieldRepository()
        r.awaitReady()
        val total = r.searchDevices("", hqOnly, limit = 100, offset = 0).total
        assertTrue(total > 5)
        val seen = mutableListOf<Long>()
        var offset = 0
        do {
            val page = r.searchDevices("", hqOnly, limit = 4, offset = offset)
            assertEquals(total, page.total)
            assertTrue(page.items.size <= 4)
            seen += page.items.map { it.device.id }
            offset += page.items.size
        } while (page.hasMore)
        assertEquals(total, seen.size)
        assertEquals(seen.size, seen.toSet().size)
    }

    @Test fun `last page reports no more and an offset past the end is empty`() = runTest {
        val r = FakeFieldRepository()
        r.awaitReady()
        val total = r.searchDevices("", hqOnly, limit = 100, offset = 0).total
        val last = r.searchDevices("", hqOnly, limit = 3, offset = total - 2)
        assertEquals(2, last.items.size)
        assertFalse(last.hasMore)
        assertTrue(r.searchDevices("", hqOnly, limit = 3, offset = total + 10).items.isEmpty())
    }

    @Test fun `a device matched by name and by IP appears once`() = runTest {
        // "10.20.1.4" matches AP IPs (.41, .42, .43, .45, .46); "AP-1FLOOR" matches names. Overlap is merged.
        val r = FakeFieldRepository()
        r.awaitReady()
        val byIp = r.searchDevices("10.20.1.4", DeviceFilters(), 100, 0).items.map { it.device.id }
        assertEquals(byIp.size, byIp.toSet().size)
        assertTrue(FakeData.AP1 in byIp)
        // "1" matches both the name "AP-1FLOOR-01" and its IP "10.20.1.41".
        val both = r.searchDevices("1", hqOnly, 100, 0)
        val ids = both.items.map { it.device.id }
        assertEquals(ids.size, ids.toSet().size)
        assertEquals(ids.size, both.total)
    }

    @Test fun `invalid paging arguments are rejected`() = runTest {
        val r = FakeFieldRepository()
        r.awaitReady()
        assertTrue(runCatching { r.searchDevices("x", DeviceFilters(), limit = 0, offset = 0) }.isFailure)
        assertTrue(runCatching { r.searchDevices("x", DeviceFilters(), limit = 10, offset = -1) }.isFailure)
    }
}
