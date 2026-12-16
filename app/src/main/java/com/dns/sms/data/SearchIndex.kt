package com.dns.sms.data

import javax.inject.Inject
import javax.inject.Singleton

/**
 * On-device full-text index of SMS bodies and senders (docid = the provider's SMS _id), in the encrypted
 * database so search doesn't scan the whole Telephony provider. unicode61 folds case and works for
 * Hindi and other scripts.
 *
 * Contentless FTS4 (`content=""`, and `matchinfo=fts3`: no per-row size table, which only ranking
 * needs): only the word index is stored, not a second copy of every message. On a synthetic 1.5 lakh
 * SMS inbox that is 11.5 MB instead of 31 MB (after [optimize]); search only ever needs the ids,
 * and the messages themselves are read from the provider. The catch is that a contentless table can't
 * delete rows, so deleted messages are recorded in [GONE] and filtered out; a rebuild ([clear]) drops both.
 *
 * Not a Room entity (Room can't declare a contentless table); created here on first use.
 * Writes are blocking and run on the caller's thread, so they join the scanner's batch transaction.
 */
@Singleton
class SearchIndex @Inject constructor(private val db: AppDatabase) {
    private val sql get() = db.openHelper.writableDatabase

    @Volatile
    private var created = false

    private fun ensure() {
        if (created) return
        sql.execSQL("CREATE VIRTUAL TABLE IF NOT EXISTS $FTS USING FTS4(content=\"\", body, address, tokenize=unicode61, matchinfo=fts3)")
        sql.execSQL("CREATE TABLE IF NOT EXISTS $GONE (id INTEGER PRIMARY KEY NOT NULL)")
        created = true
    }

    fun insert(rows: List<Row>) {
        if (rows.isEmpty()) return
        ensure()
        sql.compileStatement("INSERT OR REPLACE INTO $FTS(docid, body, address) VALUES (?, ?, ?)").use { st ->
            rows.forEach { r ->
                st.bindLong(1, r.id)
                st.bindString(2, r.body)
                st.bindString(3, r.address)
                st.executeInsert()
            }
        }
        // The provider can reuse the id of a deleted newest message: a new SMS under it is not gone.
        sql.execSQL("DELETE FROM $GONE WHERE id IN (${rows.joinToString(",") { it.id.toString() }})")
    }

    /** SMS ids matching [match] (see SearchQuery.ftsMatch), highest id (newest) first. */
    fun search(match: String, limit: Int): List<Long> {
        ensure()
        return sql.query(
            "SELECT docid FROM $FTS WHERE $FTS MATCH ? AND docid NOT IN (SELECT id FROM $GONE) ORDER BY docid DESC LIMIT $limit",
            arrayOf<Any?>(match),
        ).use { c -> buildList(c.count) { while (c.moveToNext()) add(c.getLong(0)) } }
    }

    /** Deleted messages: their words stay in the index, so they are hidden from results instead. */
    fun markGone(ids: Collection<Long>) {
        if (ids.isEmpty()) return
        ensure()
        sql.compileStatement("INSERT OR IGNORE INTO $GONE(id) VALUES (?)").use { st ->
            ids.forEach { st.bindLong(1, it); st.executeInsert() }
        }
    }

    /** Merges the index's segments into one after a rebuild (smaller and faster); takes a few seconds. */
    fun optimize() {
        ensure()
        sql.execSQL("INSERT INTO $FTS($FTS) VALUES ('optimize')")
    }

    /** Drops the whole index (and the deleted list) before a rebuild: far faster than deleting rows. */
    fun clear() {
        sql.execSQL("DROP TABLE IF EXISTS $FTS")
        sql.execSQL("DROP TABLE IF EXISTS $GONE")
        created = false
        ensure()
    }

    class Row(val id: Long, val body: String, val address: String)

    companion object {
        const val FTS = "sms_fts"
        const val GONE = "sms_fts_gone"
    }
}
