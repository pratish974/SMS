package com.dns.sms.reminders

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.dns.sms.data.ReminderDao
import com.dns.sms.data.ScanState
import com.dns.sms.data.ScanStateDao
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * One alarm for the next reminder. On the minute when "Alarms & reminders" is allowed (asked for on the
 * Reminders tab); otherwise setAndAllowWhileIdle, which fires within minutes even in Doze.
 */
@Singleton
class ReminderScheduler @Inject constructor(
    @param:ApplicationContext private val ctx: Context,
    private val reminders: ReminderDao,
    private val state: ScanStateDao,
) {
    suspend fun reschedule() {
        val now = System.currentTimeMillis()
        val last = state.get(KEY_LAST_FIRED) ?: now
        val upcoming = reminders.upcoming(now - 3L * 24 * 60 * 60 * 1000)
        val am = ctx.getSystemService(AlarmManager::class.java)
        val pi = pending()
        val next = ReminderTiming.next(upcoming, maxOf(last, now - 60_000))
        when {
            next == null -> am.cancel(pi)
            android.os.Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms() -> am.setExactAndAllowWhileIdle(
                AlarmManager.RTC_WAKEUP,
                next,
                pi
            )

            else -> am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, pi)
        }
        if (state.get(KEY_LAST_FIRED) == null) state.put(ScanState(KEY_LAST_FIRED, now))
    }

    suspend fun lastFired(): Long = state.get(KEY_LAST_FIRED) ?: System.currentTimeMillis()
    suspend fun markFired(at: Long) = state.put(ScanState(KEY_LAST_FIRED, at))

    private fun pending(): PendingIntent = PendingIntent.getBroadcast(
        ctx, 0, Intent(ctx, ReminderAlarmReceiver::class.java).setAction(ReminderAlarmReceiver.ACTION_FIRE),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private companion object { const val KEY_LAST_FIRED = "reminder_last_fired" }
}
