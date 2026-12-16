package com.dns.sms.parse

import com.dns.sms.data.SearchIndex
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Feeds the full-text search index (inbox and sent). Re-indexing the same SMS replaces it, so it is
 * idempotent. Version 2: contentless index ([SearchIndex]); the bump rebuilds it once.
 */
@Singleton
class MessageIndexProcessor @Inject constructor(private val index: SearchIndex) : MessageProcessor {
    override val key: String = "index"
    override val version: Int = 2
    override val inboxOnly: Boolean = false

    override suspend fun process(sms: ScannedSms) = index.insert(listOf(row(sms)))

    override suspend fun processBatch(batch: List<ScannedSms>) = index.insert(batch.map(::row))

    override suspend fun clear() = index.clear()

    override suspend fun afterRebuild() = index.optimize()

    private fun row(s: ScannedSms) = SearchIndex.Row(s.id, s.body, s.address)
}
