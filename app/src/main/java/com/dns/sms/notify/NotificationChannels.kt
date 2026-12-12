package com.dns.sms.notify

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationChannelGroup
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.provider.Settings
import com.dns.sms.R
import com.dns.sms.classify.Category

/**
 * Channels need no database, so they can be created on the main thread at app start.
 *
 * Each inbox section has its own channel, so Android's notification settings for this app list
 * Personal, Transactions and Promotions separately, and the switch there is the one setting for
 * that section. Personal and Transactions start on; Promotions starts off.
 */
object NotificationChannels {
    private const val GROUP_SECTIONS = "sections"

    /** The channel for messages of [category]. */
    fun forCategory(category: Category): String = when (category) {
        Category.PERSONAL -> MessageNotifier.CHANNEL_PERSONAL
        Category.TRANSACTIONS -> MessageNotifier.CHANNEL_TRANSACTIONS
        Category.PROMOTIONS -> MessageNotifier.CHANNEL_PROMOTIONS
    }

    /** Whether the user (in Android's settings) lets [channel] show notifications. */
    fun isEnabled(ctx: Context, channel: String): Boolean =
        ctx.getSystemService(NotificationManager::class.java).getNotificationChannel(channel)
            ?.let { it.importance != NotificationManager.IMPORTANCE_NONE } ?: false

    /** Android's settings page for one channel, with its on/off switch. */
    fun settingsIntent(ctx: Context, channel: String): Intent = Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
        .putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName)
        .putExtra(Settings.EXTRA_CHANNEL_ID, channel)

    fun create(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        // Importance only applies when a channel is first created; after that the user's choice wins.
        // Users of the old in-app switches keep what they had chosen.
        val legacy = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)
        val defaultOn = legacy.getBoolean("notify_default", true)
        val promoOn = legacy.getBoolean("notify_promotional", false)
        // Grouped so Android lists the sections together under their own heading, not under "Other".
        nm.createNotificationChannelGroup(NotificationChannelGroup(GROUP_SECTIONS, ctx.getString(R.string.channel_group_sections)))
        fun section(id: String, name: Int, desc: Int, on: Boolean) = nm.createNotificationChannel(
            NotificationChannel(id, ctx.getString(name), if (on) NotificationManager.IMPORTANCE_HIGH else NotificationManager.IMPORTANCE_NONE)
                .apply {
                    description = ctx.getString(desc)
                    group = GROUP_SECTIONS
                    lockscreenVisibility = Notification.VISIBILITY_PRIVATE
                },
        )
        section(MessageNotifier.CHANNEL_PERSONAL, R.string.channel_personal, R.string.channel_personal_desc, defaultOn)
        section(MessageNotifier.CHANNEL_TRANSACTIONS, R.string.channel_transactions, R.string.channel_transactions_desc, defaultOn)
        section(MessageNotifier.CHANNEL_PROMOTIONS, R.string.channel_promotions, R.string.channel_promotions_desc, promoOn)
        // MMS downloads and failed scheduled sends (not tied to one section).
        nm.createNotificationChannel(
            NotificationChannel(MessageNotifier.CHANNEL_MESSAGES, ctx.getString(R.string.channel_messages), NotificationManager.IMPORTANCE_HIGH)
                .apply { lockscreenVisibility = Notification.VISIBILITY_PRIVATE },
        )
        nm.createNotificationChannel(
            NotificationChannel(MessageNotifier.CHANNEL_OTP, ctx.getString(R.string.channel_otp), NotificationManager.IMPORTANCE_HIGH)
                .apply {
                    description = ctx.getString(R.string.channel_otp_desc)
                    group = GROUP_SECTIONS
                    lockscreenVisibility = Notification.VISIBILITY_PRIVATE
                },
        )
        nm.createNotificationChannel(
            NotificationChannel(MessageNotifier.CHANNEL_REMINDERS, ctx.getString(R.string.channel_reminders), NotificationManager.IMPORTANCE_DEFAULT)
                .apply { lockscreenVisibility = Notification.VISIBILITY_PRIVATE },
        )
    }
}
