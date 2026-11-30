package br.com.fieldcompanion.data

import br.com.fieldcompanion.data.model.Page
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PagedListTest {

    @Test fun offsetAdvancesByRowsReceivedEvenWhenTheyRepeat() {
        var list = PagedList.of(Page(listOf(1, 2, 3), total = 9, hasMore = true)) { it }
        assertEquals(3, list.nextOffset)
        // The server repeats a page (results shifted): nothing new is shown, but the offset moves.
        list = list.plus(Page(listOf(2, 3, 4), total = 9, hasMore = true))
        assertEquals(listOf(1, 2, 3, 4), list.items)
        assertEquals(6, list.nextOffset)
        list = list.plus(Page(listOf(4, 4, 4), total = 9, hasMore = true))
        assertEquals(9, list.nextOffset) // used to stay at 4 forever (visible count after dedupe)
        assertTrue(list.hasMore)
        list = list.plus(Page(listOf(7, 8, 9), total = 9, hasMore = false))
        assertEquals(listOf(1, 2, 3, 4, 7, 8, 9), list.items)
        assertFalse(list.hasMore)
    }

    @Test fun aLatePageOfAnEarlierSearchIsIgnored() {
        // Full first page for "sw", then the user types "rt": a Load more still in flight for "sw"
        // must not land on the "rt" list with the old offset.
        val sw = PagedList.of(Page(listOf(1, 2), total = 10, hasMore = true), search = "sw") { it }
        val rt = PagedList.of(Page(listOf(7), total = 1, hasMore = false), search = "rt") { it }
        val late = Page(listOf(3, 4), total = 10, hasMore = true)
        assertEquals(rt, rt.plus(late, forSearch = "sw"))
        assertEquals(listOf(1, 2, 3, 4), sw.plus(late, forSearch = "sw").items)
        assertEquals(1, rt.nextOffset)
    }

    @Test fun anEmptyPageEndsTheListAndANewSearchStartsOver() {
        val list = PagedList.of(Page(listOf("a"), total = 5, hasMore = true)) { it }.plus(Page(emptyList(), total = 5, hasMore = true))
        assertFalse(list.hasMore)
        val fresh = PagedList.of(Page(listOf("x"), total = 1, hasMore = false)) { it }
        assertEquals(1, fresh.nextOffset)
        assertEquals(listOf("x"), fresh.items)
    }
}
