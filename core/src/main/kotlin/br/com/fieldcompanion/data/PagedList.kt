package br.com.fieldcompanion.data

import br.com.fieldcompanion.data.model.Page

/**
 * Rows shown for a paged search, built from successive [Page]s. [nextOffset] advances by the rows
 * each page *returned*, not by the rows kept after removing duplicates: a page that repeats rows
 * (results shifted between requests) still moves the offset on, so "Load more" can't ask for the
 * same page forever. Start a new one when the search changes.
 */
data class PagedList<T, K>(
    /** The search these rows belong to; a page for another search is ignored. */
    val search: Any?,
    val items: List<T>,
    val nextOffset: Int,
    val total: Int,
    val hasMore: Boolean,
    private val keys: Set<K>,
    private val keyOf: (T) -> K,
) {
    /** Adds a page fetched for [forSearch]; a late page of an earlier search changes nothing. */
    fun plus(page: Page<T>, forSearch: Any?): PagedList<T, K> = if (forSearch != search) this else plus(page)

    fun plus(page: Page<T>): PagedList<T, K> {
        val seen = keys.toMutableSet()
        val fresh = page.items.filter { seen.add(keyOf(it)) }
        return copy(
            items = items + fresh,
            nextOffset = nextOffset + page.items.size,
            total = page.total,
            // An empty page ends it too, whatever the server says.
            hasMore = page.hasMore && page.items.isNotEmpty(),
            keys = seen,
        )
    }

    companion object {
        fun <T, K> of(first: Page<T>, search: Any? = null, keyOf: (T) -> K): PagedList<T, K> =
            PagedList(search, emptyList(), 0, first.total, true, emptySet(), keyOf).plus(first)
    }
}
