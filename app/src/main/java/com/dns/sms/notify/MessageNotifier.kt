package com.dns.sms.notify

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.os.Build
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.widget.RemoteViews
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.Person
import androidx.core.app.RemoteInput
import com.dns.sms.InternalLinkActivity
import com.dns.sms.R
import com.dns.sms.classify.Category
import com.dns.sms.classify.FolderResolver
import com.dns.sms.classify.Folders
import com.dns.sms.classify.OtpDetector
import com.dns.sms.data.SenderOverrideDao
import com.dns.sms.parse.Money
import com.dns.sms.parse.TransactionAlert
import com.dns.sms.receive.NotificationActionReceiver
import com.dns.sms.security.UrlRisk
import com.dns.sms.settings.AppSettings
import com.dns.sms.sms.ContactNames
import com.dns.sms.sms.ConversationRepository
import com.dns.sms.sms.ConversationThread
import com.dns.sms.sms.Message
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * One notification per conversation, all bundled under one app-level summary (like SMS Organizer):
 * the shade shows "SMS • 3" with each conversation listed beneath it. Content is hidden on the lock
 * screen (VISIBILITY_PRIVATE).
 * OTPs use their own channel with a "Copy code" action (Requirement.md section 4, OTP).
 */
@Singleton
class MessageNotifier @Inject constructor(
    @param:ApplicationContext private val ctx: Context,
    private val repo: ConversationRepository,
    private val contacts: ContactNames,
    private val manager: NotificationManagerCompat,
    private val settings: AppSettings,
    private val overrides: SenderOverrideDao,
    private val threadMetas: com.dns.sms.data.ThreadMetaDao,
    private val shortcuts: ConversationShortcuts,
    private val smart: com.dns.sms.classify.SmartSorter,
    private val spamStore: com.dns.sms.security.SpamStore,
) {
    fun canPost(): Boolean =
        (Build.VERSION.SDK_INT < 33 ||
            ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) &&
            manager.areNotificationsEnabled()

    suspend fun notifyThread(threadId: Long) {
        if (!canPost()) return
        val thread = com.dns.sms.util.Perf.time("notify.thread") { repo.thread(threadId) } ?: return
        if (thread.unread == 0) { cancel(threadId); return }
        // Muted conversation: messages still arrive and count as unread, but no notification.
        if (threadMetas.one(threadId)?.muted == true) { cancel(threadId); return }
        // Collapsed, Android shows only the newest message; expanded shows these (the newest two).
        // Older unread messages are counted in the header instead of listed.
        val incoming = repo.loadMessages(threadId, 50).filter { !it.outgoing }.takeLast(thread.unread.coerceIn(1, SHOWN_MESSAGES))
        val latest = incoming.lastOrNull() ?: return

        val otp = OtpDetector.extract(latest.body)
        val txn = if (otp == null) TransactionAlert.from(latest.address.orEmpty(), latest.body) else null
        if (otp != null) {
            if (settings.notifyOtp.value) postOtp(thread, latest, otp) else cancel(threadId)
            return
        }
        // Each section has its own channel; the user turns sections on or off in Android's settings.
        val channel = NotificationChannels.forCategory(category(thread))
        when {
            !NotificationChannels.isEnabled(ctx, channel) -> cancel(threadId)
            txn != null -> postTransaction(thread, latest, txn, channel)
            else -> postConversation(thread, incoming, channel)
        }
    }

    private suspend fun category(t: ConversationThread): Category {
        val key = Folders.keyFor(t)
        val overrideMap = overrides.get(key)?.let { mapOf(key to it.category) }.orEmpty()
        return FolderResolver.threadCategory(t.id, t.addresses, t.snippet, overrideMap, contacts::isSavedContact, smart)
    }

    private fun postConversation(thread: ConversationThread, incoming: List<Message>, channel: String) {
        val unread = thread.unread
        val me = Person.Builder().setName(ctx.getString(R.string.you)).build()
        val style = NotificationCompat.MessagingStyle(me)
            .setConversationTitle(if (thread.isGroup) thread.title else null)
            .setGroupConversation(thread.isGroup)
        incoming.forEach { m ->
            val sender = Person.Builder().setName(m.address?.let(contacts::displayName) ?: thread.title).build()
            style.addMessage(textOf(m), m.dateMillis, sender)
        }
        // The shortcut stays published (share sheet, launcher) but is deliberately not linked to the
        // notification: linked, Android lifts each conversation out of the app's group into its own
        // "Conversations" card, so they could not be bundled under one summary.
        shortcuts.publish(thread)
        val n = NotificationCompat.Builder(ctx, channel)
            .setSmallIcon(R.drawable.ic_notification)
            .setStyle(style)
            // "5 new messages" in the header once there are more unread than the two shown.
            .setNumber(unread)
            .apply { if (unread > incoming.size) setSubText(ctx.resources.getQuantityString(R.plurals.new_messages_count, unread, unread)) }
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setGroup(GROUP_KEY)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(publicVersion(channel, R.string.new_message))
            .setContentIntent(openThreadIntent(thread.id))
            .setAutoCancel(true)
            .addAction(replyAction(thread.id))
            .addAction(markReadAction(thread.id))
            .build()
        post(thread.id, n)
    }

    /**
     * OTP notification (reference 2026-11-19): the code large, "OTP from <sender>" below, and Copy / Delete
     * buttons right in the notification, so the code can be copied without expanding it. Content stays
     * hidden on the lock screen (public version).
     */
    private fun postOtp(thread: ConversationThread, m: Message, code: String) {
        val copy = messageIntent(NotificationActionReceiver.ACTION_COPY_CODE, thread.id, m)
        val delete = messageIntent(NotificationActionReceiver.ACTION_DELETE_MESSAGE, thread.id, m)
        val view = RemoteViews(ctx.packageName, R.layout.notif_otp).apply {
            setTextViewText(R.id.otp_code, code)
            setTextViewText(R.id.otp_from, ctx.getString(R.string.otp_from, thread.title))
            setOnClickPendingIntent(R.id.otp_copy, copy)
            setOnClickPendingIntent(R.id.otp_delete, delete)
        }
        // The buttons live in the custom view; watches and Auto get the same two as regular actions.
        val wear = NotificationCompat.WearableExtender()
            .addAction(NotificationCompat.Action.Builder(R.drawable.ic_notif_copy, ctx.getString(R.string.copy), copy).build())
            .addAction(NotificationCompat.Action.Builder(R.drawable.ic_notif_delete, ctx.getString(R.string.delete), delete).build())
        val n = NotificationCompat.Builder(ctx, CHANNEL_OTP)
            .setSmallIcon(R.drawable.ic_notification)
            // Title/text stay set for accessibility, watches and the "ongoing" summary.
            .setContentTitle(code)
            .setContentText(ctx.getString(R.string.otp_from, thread.title))
            .setStyle(NotificationCompat.DecoratedCustomViewStyle())
            .setCustomContentView(view)
            .setCustomHeadsUpContentView(view)
            .setCustomBigContentView(view)
            .extend(wear)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setGroup(GROUP_KEY)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(publicVersion(CHANNEL_OTP, R.string.otp_received))
            .setContentIntent(openThreadIntent(thread.id))
            .setAutoCancel(true)
            .setTimeoutAfter(OTP_TIMEOUT_MS)
            .build()
        post(thread.id, n)
    }

    /**
     * Bank transaction (reference 2026-11-24): "- ₹ 3,500 UPI" in red when money left the account,
     * "+ ₹ 200 IMPS" in green when it arrived, "From/To <bank> <account>" below, and a bank icon.
     * Expanded: Mark read and Balance (opens the Finance tab, which keeps its own lock).
     */
    private fun postTransaction(thread: ConversationThread, m: Message, t: TransactionAlert, channel: String) {
        val sign = if (t.debit) "- " else "+ "
        val amount = sign + Money.formatInr(t.amount)
        val title = SpannableStringBuilder(amount).apply {
            setSpan(ForegroundColorSpan(ctx.getColor(if (t.debit) R.color.notif_debit else R.color.notif_credit)), 0, amount.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            setSpan(StyleSpan(Typeface.BOLD), 0, amount.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            append("  ").append(t.mode)
        }
        val account = listOf(t.bank, t.mask).filter { it.isNotBlank() }.joinToString(" ")
        val sub = ctx.getString(if (t.debit) R.string.txn_from else R.string.txn_to, account)
        val view = RemoteViews(ctx.packageName, R.layout.notif_txn).apply {
            setTextViewText(R.id.txn_title, title)
            setTextViewText(R.id.txn_account, sub)
        }
        val balance = NotificationCompat.Action.Builder(
            R.drawable.ic_notif_bank, ctx.getString(R.string.balance),
            PendingIntent.getActivity(
                ctx, 0,
                Intent(ctx, InternalLinkActivity::class.java).setAction(InternalLinkActivity.ACTION_VIEW_FINANCE),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            ),
        ).build()
        val n = NotificationCompat.Builder(ctx, channel)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(sub)
            .setStyle(NotificationCompat.DecoratedCustomViewStyle())
            .setCustomContentView(view)
            .setCustomHeadsUpContentView(view)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setGroup(GROUP_KEY)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(publicVersion(channel, R.string.new_message))
            .setContentIntent(openThreadIntent(thread.id))
            .setWhen(m.dateMillis)
            .setAutoCancel(true)
            .addAction(markReadAction(thread.id))
            .addAction(balance)
            .build()
        post(thread.id, n)
    }

    /** Copy / Delete for one message. The receiver re-reads the message; nothing sensitive rides in the intent. */
    private fun messageIntent(action: String, threadId: Long, m: Message): PendingIntent = PendingIntent.getBroadcast(
        ctx, (threadId.toInt() * 4) + (action.hashCode() and 3),
        Intent(ctx, NotificationActionReceiver::class.java).setAction(action).setPackage(ctx.packageName)
            .setData(NotificationActionReceiver.threadUri(threadId))
            .putExtra(NotificationActionReceiver.EXTRA_MESSAGE_KIND, m.kind.name)
            .putExtra(NotificationActionReceiver.EXTRA_MESSAGE_ID, m.id),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun post(threadId: Long, n: Notification) {
        try {
            manager.notify(TAG, threadId.toInt(), n)
            updateSummary(posted = threadId.toInt() to n)
        } catch (_: SecurityException) {
            // Notification permission revoked between the check and here.
        }
    }

    /**
     * The group's root entry: app name, total unread, and the newest conversations as lines.
     * Silent (the children alert). Removed with the last child. [posted]/[removed] patch the active
     * list, because Android posts asynchronously and may not report a just-posted change yet.
     */
    private fun updateSummary(posted: Pair<Int, Notification>? = null, removed: Int? = null) {
        val active = runCatching { ctx.getSystemService(NotificationManager::class.java).activeNotifications }.getOrNull() ?: return
        val children = active.filter { it.tag == TAG && it.notification.group == GROUP_KEY }
            .associateTo(HashMap()) { it.id to it.notification }
        removed?.let(children::remove)
        posted?.let { (id, n) -> children[id] = n }
        try {
            if (children.isEmpty()) { manager.cancel(SUMMARY_TAG, SUMMARY_ID); return }
            val newestFirst = children.values.sortedByDescending { it.`when` }
            val total = children.values.sumOf { it.number.coerceAtLeast(1) }
            val countText = ctx.resources.getQuantityString(R.plurals.new_messages_count, total, total)
            val style = NotificationCompat.InboxStyle().setSummaryText(countText)
            newestFirst.take(SUMMARY_LINES).forEach { style.addLine(summaryLine(it)) }
            val channel = newestFirst.first().channelId ?: CHANNEL_MESSAGES
            val open = ctx.packageManager.getLaunchIntentForPackage(ctx.packageName)?.let {
                PendingIntent.getActivity(ctx, 0, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            }
            val summary = NotificationCompat.Builder(ctx, channel)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(ctx.getString(R.string.app_name))
                .setContentText(countText)
                .setStyle(style)
                .setNumber(total)
                .setWhen(newestFirst.first().`when`)
                .setGroup(GROUP_KEY)
                .setGroupSummary(true)
                .setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_CHILDREN)
                .setCategory(NotificationCompat.CATEGORY_MESSAGE)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setPublicVersion(publicVersion(channel, R.string.new_message))
                .setAutoCancel(true)
                .apply { open?.let(::setContentIntent) }
                .build()
            manager.notify(SUMMARY_TAG, SUMMARY_ID, summary)
        } catch (_: SecurityException) {
        }
    }

    /** "Sender: text" of a child's newest message (MessagingStyle), else its title and text. */
    private fun summaryLine(n: Notification): CharSequence {
        val last = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(n)?.messages?.lastOrNull()
        val who = last?.person?.name ?: n.extras.getCharSequence(Notification.EXTRA_TITLE)
        val what = last?.text ?: n.extras.getCharSequence(Notification.EXTRA_TEXT)
        return listOfNotNull(who, what).joinToString(": ")
    }

    /** A dangerous link is not shown at all, so a half-awake tap or a smartwatch can't be tricked by it. */
    private fun textOf(m: Message): String = UrlRisk.displaySafe(rawTextOf(m))

    private fun rawTextOf(m: Message): String {
        val bad = UrlRisk.dangerousLinks(m.address.orEmpty(), m.body)
        if (bad.isEmpty()) {
            // Possible spam still notifies (a guess never silences a message), with a short warning first.
            if (m.outgoing) return m.body
            val address = m.address.orEmpty()
            val verdict = runCatching {
                com.dns.sms.security.SpamCheck.assess(
                    address,
                    m.body,
                    contacts.isSavedContact(address),
                    spamStore.isNotSpam(address),
                    nanoSaysSpam = spamStore.nanoVerdicts()[m.id],
                    modelSpamProbability = smart.spamProbability(address, m.body),
                )
            }.getOrNull()
            return if (verdict?.showBanner == true) ctx.getString(R.string.notif_spam_prefix) + m.body else m.body
        }
        val hidden = ctx.getString(R.string.notif_link_hidden)
        val sb = StringBuilder(m.body)
        bad.sortedByDescending { it.first }.forEach { sb.replace(it.first, it.last + 1, hidden) }
        return ctx.getString(R.string.notif_scam_prefix) + sb
    }

    private fun publicVersion(channel: String, title: Int) = NotificationCompat.Builder(ctx, channel)
        .setSmallIcon(R.drawable.ic_notification)
        .setContentTitle(ctx.getString(title))
        .build()

    private fun replyAction(threadId: Long) = NotificationCompat.Action.Builder(
        R.drawable.ic_notification, ctx.getString(R.string.reply), actionIntent(NotificationActionReceiver.ACTION_REPLY, threadId, mutable = true),
    ).addRemoteInput(RemoteInput.Builder(NotificationActionReceiver.KEY_REPLY).setLabel(ctx.getString(R.string.reply)).build())
        .setAllowGeneratedReplies(false)
        .build()

    private fun markReadAction(threadId: Long) = NotificationCompat.Action.Builder(
        R.drawable.ic_notification, ctx.getString(R.string.mark_read), actionIntent(NotificationActionReceiver.ACTION_MARK_READ, threadId, mutable = false),
    ).build()

    fun cancel(threadId: Long) {
        manager.cancel(TAG, threadId.toInt())
        updateSummary(removed = threadId.toInt())
    }

    fun openThreadIntent(threadId: Long): PendingIntent = PendingIntent.getActivity(
        ctx, threadId.toInt(),
        Intent(ctx, InternalLinkActivity::class.java).setAction(InternalLinkActivity.ACTION_VIEW_THREAD)
            .putExtra(InternalLinkActivity.EXTRA_THREAD_ID, threadId),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    /** Reply must be mutable (RemoteInput fills in the text); it is explicit to our non-exported receiver. */
    private fun actionIntent(action: String, threadId: Long, mutable: Boolean): PendingIntent = PendingIntent.getBroadcast(
        ctx, threadId.toInt(),
        // The conversation rides in the data URI, not an extra: a fill-in (RemoteInput, or anyone else who
        // holds this mutable PendingIntent) can add or overwrite extras, but not data that is already set.
        Intent(ctx, NotificationActionReceiver::class.java).setAction(action).setPackage(ctx.packageName)
            .setData(NotificationActionReceiver.threadUri(threadId)),
        // S16: the reply must stay mutable for RemoteInput; it is also one-shot (the notification is
        // replaced after each reply) and package-locked.
        (if (mutable) PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_ONE_SHOT else PendingIntent.FLAG_IMMUTABLE) or
            PendingIntent.FLAG_UPDATE_CURRENT,
    )

    companion object {
        const val CHANNEL_MESSAGES = "messages"
        const val CHANNEL_PERSONAL = "personal"
        const val CHANNEL_TRANSACTIONS = "transactions"
        const val CHANNEL_PROMOTIONS = "promotions"
        const val CHANNEL_OTP = "otp"
        const val CHANNEL_REMINDERS = "reminders"
        private const val TAG = "thread"
        private const val GROUP_KEY = "com.dns.sms.MESSAGES"
        private const val SUMMARY_TAG = "summary"
        private const val SUMMARY_ID = 0
        private const val SUMMARY_LINES = 5
        private const val OTP_TIMEOUT_MS = 15 * 60 * 1000L

        /** Messages listed in an expanded conversation notification; the rest are only counted. */
        private const val SHOWN_MESSAGES = 2
    }
}
