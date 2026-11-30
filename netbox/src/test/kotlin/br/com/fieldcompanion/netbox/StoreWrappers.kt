package br.com.fieldcompanion.netbox

import br.com.fieldcompanion.data.local.LocalStore
import br.com.fieldcompanion.data.local.SiteSnapshot
import br.com.fieldcompanion.data.local.SiteStaging

/**
 * [inner] with the download's swap ([SiteStaging.commit]) replaced by [commit], which receives the
 * real commit to call (or not). Downloads save through staging since full copies (issue #4).
 */
internal fun LocalStore.onCommit(commit: suspend (SiteSnapshot, suspend () -> Unit) -> Unit): LocalStore {
    val inner = this
    return object : LocalStore by inner {
        override suspend fun stageSite(siteId: Long): SiteStaging {
            val staging = inner.stageSite(siteId)
            return object : SiteStaging by staging {
                override suspend fun commit(snapshot: SiteSnapshot) = commit(snapshot) { staging.commit(snapshot) }
            }
        }
    }
}
