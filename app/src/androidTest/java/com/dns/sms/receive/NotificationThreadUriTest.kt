package com.dns.sms.receive

import android.content.Intent
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

/** The notification actions take the conversation only from the data URI, which a fill-in can't replace. */
@RunWith(AndroidJUnit4::class)
class NotificationThreadUriTest {
    @Test
    fun roundTrips() {
        assertEquals(42L, NotificationActionReceiver.threadIdOf(NotificationActionReceiver.threadUri(42)))
    }

    @Test
    fun rejectsOtherUris() {
        listOf(null, "smsapp-notification://thread/0", "smsapp-notification://thread/-3", "smsapp-notification://thread/x",
            "smsapp-notification://other/5", "https://thread/5", "smsapp-notification://thread/5/6")
            .forEach { assertNull(it, NotificationActionReceiver.threadIdOf(it?.let(Uri::parse))) }
    }

    @Test
    fun fillInCannotChangeTheConversation() {
        val original = Intent(NotificationActionReceiver.ACTION_REPLY).setData(NotificationActionReceiver.threadUri(7))
        // What a mutable PendingIntent does with a sender's intent (no FILL_IN_DATA flag at creation).
        original.fillIn(Intent().setData(NotificationActionReceiver.threadUri(99)).putExtra("thread_id", 99L), 0)
        assertEquals(7L, NotificationActionReceiver.threadIdOf(original.data))
    }
}
