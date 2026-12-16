package com.dns.sms.reminders

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.dns.sms.InternalLinkActivity
import com.dns.sms.R
import com.dns.sms.data.Reminder
import com.dns.sms.notify.MessageNotifier
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.*

/**
 * Reminder notifications. One notification per reminder (same id), so a later one (a ticket that got
 * confirmed, an overdue bill) replaces the earlier one instead of piling up.
 */
object ReminderNotifier {
    enum class Kind { UPCOMING, OVERDUE, UPDATED }

    fun post(ctx: Context, r: Reminder, kind: Kind) {
        val whenText =
            DateTimeFormatter.ofPattern(if (r.timeKnown) "EEE, d MMM, h:mm a" else "EEE, d MMM", Locale.getDefault())
                .format(Instant.ofEpochMilli(r.dueAt).atZone(ZoneId.systemDefault()))
        val open = PendingIntent.getActivity(
            ctx, (r.id % Int.MAX_VALUE).toInt(),
            Intent(ctx, InternalLinkActivity::class.java).setAction(InternalLinkActivity.ACTION_VIEW_REMINDERS),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val title = when (kind) {
            Kind.UPCOMING -> r.title
            Kind.OVERDUE -> ctx.getString(R.string.reminder_overdue_title, r.title)
            Kind.UPDATED -> ctx.getString(
                if (r.status == Reminder.STATUS_CHART_PREPARED) R.string.reminder_chart_prepared_title else R.string.reminder_confirmed_title,
                r.title,
            )
        }
        val n = NotificationCompat.Builder(ctx, MessageNotifier.CHANNEL_REMINDERS)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(text(ctx, r, whenText))
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(
                NotificationCompat.Builder(ctx, MessageNotifier.CHANNEL_REMINDERS)
                    .setSmallIcon(R.drawable.ic_notification).setContentTitle(ctx.getString(R.string.reminder_due))
                    .build(),
            )
            .setContentIntent(open)
            // Waiting-list ticket: the action opens Reminders, where "Check PNR status" shows the SMS
            // and its charges before anything is sent.
            .let { b ->
                if (kind == Kind.UPCOMING && ReminderTiming.waitlisted(r)) b.addAction(
                    0,
                    ctx.getString(R.string.check_pnr_status),
                    open
                ) else b
            }
            .build()
        try {
            NotificationManagerCompat.from(ctx).notify(TAG, (r.id % Int.MAX_VALUE).toInt(), n)
        } catch (_: SecurityException) {
        }
    }

    /** Trips show the seat (and train/PNR); movies show screen and seats; others their detail. */
    private fun text(ctx: Context, r: Reminder, whenText: String): String = when (r.kind) {
        "TRAIN" -> listOfNotNull(
            ctx.getString(R.string.ticket_not_confirmed).takeIf { ReminderTiming.waitlisted(r) },
            whenText, r.vehicleNo?.let { ctx.getString(R.string.train_number, it) },
            r.seat?.let { ctx.getString(R.string.reminder_seat, it) }, r.ref?.let { "PNR $it" },
        )

        "MOVIE" -> listOfNotNull(
            whenText,
            r.detail,
            r.vehicleNo,
            r.seat?.let { ctx.getString(R.string.reminder_seat, it) })

        "FLIGHT" -> listOfNotNull(
            whenText + (r.arriveAt?.let {
                " – " + DateTimeFormatter.ofPattern("h:mm a", Locale.getDefault())
                    .format(Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()))
            } ?: ""),
            r.vehicleNo, r.ref?.let { "PNR $it" },
        )

        "BILL" -> listOfNotNull(whenText, r.account)
        "HOTEL" -> listOfNotNull(
            ctx.getString(R.string.check_in) + " " + whenText,
            r.ref?.let { ctx.getString(R.string.booking_id) + " " + it })

        else -> listOfNotNull(r.detail, whenText)
    }.joinToString(" · ")

    private const val TAG = "reminder"
}
