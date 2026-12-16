package com.dns.sms.data

import androidx.room.*
import kotlinx.coroutines.flow.Flow

/** A reminder: parsed from SMS (bills, movies, bus, flights, trains) or added by hand. */
@Entity(
    tableName = "reminder",
    indices = [Index(value = ["sourceMessageId", "kind"], unique = true), Index("dueAt")],
)
data class Reminder(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    /** BILL, MOVIE, BUS, FLIGHT, TRAIN, EVENT or MANUAL. */
    val kind: String,
    val title: String,
    val detail: String?,
    val dueAt: Long,
    /** null for manual reminders. */
    val sourceMessageId: Long?,
    val threadId: Long?,
    val dismissed: Boolean = false,
    /** Travel: booking reference (train PNR); one trip per ref even when several SMS mention it. */
    val ref: String? = null,
    /** Travel: train number. Movies: the screen ("Screen 3", "Audi 2"). */
    val vehicleNo: String? = null,
    val fromCode: String? = null,
    val toCode: String? = null,
    /** Travel: coach + berth ("S12 44") or waiting-list status ("WL 12"). Movies: seat numbers ("H12, H13"). */
    val seat: String? = null,
    /** False when only the date is known; [dueAt] is then the end of that day. */
    val timeKnown: Boolean = true,
    /** Travel: latest booking status from a later SMS, e.g. [STATUS_CHART_PREPARED]; null if none yet. */
    val status: String? = null,
    /** Bills: [com.dns.sms.classify.SenderKey] of the biller, to match a later "payment received" SMS. */
    val senderKey: String? = null,
    /** Bills: amount due, formatted ("₹ 1,535"). */
    val amount: String? = null,
    /** Bills: account / card / consumer number, masked to the last digits ("XX1234"). */
    val account: String? = null,
    /** Bills: payment link from the SMS (Pay button; always confirmed before opening). */
    val url: String? = null,
    /** Flights: arrival time, when the SMS gives one. */
    val arriveAt: Long? = null,
    /** Flights: passenger name as written ("MR. KUMAR"). */
    val passenger: String? = null,
    /** Trains: boarding station code when the SMS names one ("Boarding at KKW"). */
    val boarding: String? = null,
    /** Trains: train name ("KARNATAKA EXP"). */
    val vehicleName: String? = null,
    /** Made by Gemini Nano from an SMS the rule parsers missed; kept when the parsers re-run. */
    @ColumnInfo(defaultValue = "0") val aiMade: Boolean = false,
) {
    companion object {
        const val STATUS_CHART_PREPARED = "CHART_PREPARED"

        /** Bills: a payment SMS from the same biller arrived, so the bill was dismissed automatically. */
        const val STATUS_PAID = "PAID"
    }
}

@Dao
interface ReminderDao {
    /**
     * The Reminders tab: anything due today or later (it stays until its day ends), plus unpaid bills
     * whatever their date (they stay until paid or marked done). [dayStart] is the start of today.
     */
    // A trip stays upcoming until the day it ends (overnight flight's arrival, hotel check-out).
    @Query("SELECT * FROM reminder WHERE dismissed = 0 AND (COALESCE(arriveAt, dueAt) >= :dayStart OR kind = 'BILL') ORDER BY dueAt ASC")
    fun observeUpcoming(dayStart: Long): Flow<List<Reminder>>

    @Query("SELECT * FROM reminder WHERE dismissed = 1 OR (COALESCE(arriveAt, dueAt) < :dayStart AND kind != 'BILL') ORDER BY dueAt DESC LIMIT 300")
    fun observePast(dayStart: Long): Flow<List<Reminder>>

    /** Unpaid bills from [senderKey] created from SMS older than [beforeMessageId]. */
    @Query("SELECT * FROM reminder WHERE kind = 'BILL' AND dismissed = 0 AND senderKey = :senderKey AND sourceMessageId < :beforeMessageId")
    suspend fun unpaidBills(senderKey: String, beforeMessageId: Long): List<Reminder>

    /** Every unpaid bill created from an SMS older than [beforeMessageId] (payments from another sender). */
    @Query("SELECT * FROM reminder WHERE kind = 'BILL' AND dismissed = 0 AND sourceMessageId < :beforeMessageId")
    suspend fun allUnpaidBills(beforeMessageId: Long): List<Reminder>

    /** Credit-card bills not yet paid or done: the Finance tab's card dues. */
    @Query("SELECT * FROM reminder WHERE kind = 'BILL' AND dismissed = 0 AND detail = :detail ORDER BY dueAt ASC")
    fun observeCardDues(detail: String): Flow<List<Reminder>>

    @Query("SELECT * FROM reminder WHERE dismissed = 0 AND dueAt >= :now")
    suspend fun upcoming(now: Long): List<Reminder>

    @Query("SELECT * FROM reminder WHERE id = :id")
    suspend fun get(id: Long): Reminder?

    @Query("SELECT * FROM reminder WHERE sourceMessageId = :messageId AND kind = :kind")
    suspend fun forMessage(messageId: Long, kind: String): Reminder?

    /** Messages of a thread that already have a reminder (hides "Set reminder?"). */
    @Query("SELECT sourceMessageId FROM reminder WHERE threadId = :threadId AND sourceMessageId IS NOT NULL")
    fun observeMessageIds(threadId: Long): Flow<List<Long>>

    @Query("SELECT EXISTS(SELECT 1 FROM reminder WHERE sourceMessageId = :messageId)")
    suspend fun hasForMessage(messageId: Long): Boolean

    @Query("SELECT * FROM reminder WHERE kind = :kind AND ref = :ref LIMIT 1")
    suspend fun forRef(kind: String, ref: String): Reminder?

    @Upsert
    suspend fun upsert(r: Reminder): Long

    @Query("UPDATE reminder SET dismissed = 1 WHERE id = :id")
    suspend fun dismiss(id: Long)

    @Query("UPDATE reminder SET dismissed = 1, status = :status WHERE id = :id")
    suspend fun dismissWithStatus(id: Long, status: String)

    @Query("DELETE FROM reminder WHERE id = :id")
    suspend fun delete(id: Long)

    /** Parsed reminders only: a manual reminder with an attached SMS also has a sourceMessageId. */
    @Query("DELETE FROM reminder WHERE sourceMessageId IS NOT NULL AND kind != 'MANUAL' AND dismissed = 0 AND aiMade = 0")
    suspend fun clearParsedActive()
}

/** A shipment, grouped by merchant + order id. */
@Entity(tableName = "shop_order")
data class ShopOrder(
    @PrimaryKey val key: String,
    val merchant: String,
    val title: String,
    val orderId: String?,
    /** DISPATCHED, OUT_FOR_DELIVERY, ARRIVING, DELIVERED, CANCELLED, PLACED. */
    val status: String,
    val statusAt: Long,
    /** Tracking link as written in the SMS. Shown to the user before opening; never auto-opened. */
    val url: String?,
    val expectedAt: Long?,
    val threadId: Long?,
)

@Entity(tableName = "order_event", primaryKeys = ["orderKey", "messageId"])
data class OrderEvent(
    val orderKey: String,
    val messageId: Long,
    val status: String,
    val at: Long,
)

@Dao
interface OrderDao {
    /** Not delivered/cancelled and updated recently: the "delivered" SMS often comes from a courier
     *  under another key, so old shipments would otherwise stay "active" forever. */
    @Query("SELECT * FROM shop_order WHERE status NOT IN ('DELIVERED', 'CANCELLED') AND statusAt >= :since ORDER BY statusAt DESC")
    fun observeActive(since: Long): Flow<List<ShopOrder>>

    @Query("SELECT * FROM shop_order ORDER BY statusAt DESC LIMIT 300")
    fun observeAll(): Flow<List<ShopOrder>>

    @Query("SELECT * FROM shop_order WHERE `key` = :key")
    suspend fun get(key: String): ShopOrder?

    @Query("SELECT * FROM shop_order WHERE `key` = :key")
    fun observe(key: String): Flow<ShopOrder?>

    @Query("SELECT * FROM order_event WHERE orderKey = :key ORDER BY at DESC")
    fun observeEvents(key: String): Flow<List<OrderEvent>>

    @Upsert
    suspend fun upsert(o: ShopOrder)

    @Upsert
    suspend fun upsertEvent(e: OrderEvent)

    @Query("DELETE FROM shop_order")
    suspend fun clearOrders()

    @Query("DELETE FROM order_event")
    suspend fun clearEvents()
}
