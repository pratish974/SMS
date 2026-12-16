package com.dns.sms.sms

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.ContactsContract
import android.telephony.PhoneNumberUtils
import android.telephony.TelephonyManager
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.combine
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.time.Duration.Companion.milliseconds

/** Display names and photos from contacts, used only when READ_CONTACTS is granted. Cached per process. */
@Singleton
class ContactNames @Inject constructor(@param:ApplicationContext private val ctx: Context) {
    private class Entry(val name: String, val photo: String?)

    /**
     * Every phone number in the address book, read in ONE query (name + photo thumbnail), keyed by
     * [keyOf] (one key per real number). Replaces one PhoneLookup per number: with 1,000 personal conversations
     * that cost 2.2 s on every inbox load (perf test, 10 lakh SMS, 2026-11-22).
     */
    @Volatile private var directory: Map<String, Entry>? = null

    private fun directory(): Map<String, Entry> = directory ?: synchronized(this) {
        directory ?: com.dns.sms.util.Perf.time("contacts.directory") { loadDirectory() }.also { directory = it }
    }

    private fun loadDirectory(): Map<String, Entry> = runCatching {
        val out = HashMap<String, Entry>()
        ctx.contentResolver.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            arrayOf(
                ContactsContract.CommonDataKinds.Phone.NUMBER,
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                ContactsContract.CommonDataKinds.Phone.PHOTO_THUMBNAIL_URI,
            ),
            null, null, null,
        )?.use { c ->
            while (c.moveToNext()) {
                val key = keyOf(c.getString(0) ?: continue) ?: continue
                val name = c.getString(1)?.takeIf { it.isNotBlank() } ?: continue
                val existing = out[key]
                // Same number saved twice: keep the entry that has a photo.
                if (existing == null || (existing.photo == null && c.getString(2) != null)) out[key] = Entry(name, c.getString(2))
            }
        }
        out
    }.getOrDefault(emptyMap())

    /** The SIM's country ("IN"), used to read numbers saved without a country code. Re-read by [invalidate]. */
    @Volatile private var homeIsoCache: String? = null
    private fun homeIso(): String = homeIsoCache ?: (
        runCatching { ctx.getSystemService(TelephonyManager::class.java)?.simCountryIso }.getOrNull()
            ?.uppercase()?.takeIf { it.length == 2 } ?: "IN"
        ).also { homeIsoCache = it }

    /**
     * One key per real number, so "+91 98000 12345", "09800012345" and "98000 12345" are one contact but a
     * foreign number ending in the same 10 digits is not (SECURITY_AUDIT M-2). [PhoneNumbers.key] on an
     * Indian SIM; elsewhere the E.164 number, falling back to [PhoneNumbers.key] for short codes and numbers
     * Android can't read. Null for non-numbers.
     */
    private fun keyOf(address: String): String? {
        if (!PhoneNumbers.isPhoneLike(address)) return null
        val iso = homeIso()
        // Indian SIM: PhoneNumbers.key groups numbers the same way E.164 would (+91 / 0 / 91 forms are one,
        // other country codes kept), with no libphonenumber parse for every contact and conversation.
        if (iso == "IN") return PhoneNumbers.key(address)
        // Parsing a number costs tens of microseconds; the inbox asks for the same addresses on every load.
        keys[address]?.let { return it.ifEmpty { null } }
        val key = (if (address.count { it.isDigit() } >= 7) PhoneNumberUtils.formatNumberToE164(address, iso) else null)
            ?: PhoneNumbers.key(address)
        if (keys.size < MAX_CACHED_KEYS) keys[address] = key.orEmpty()
        return key
    }

    private val keys = java.util.concurrent.ConcurrentHashMap<String, String>()

    private fun checkGranted() =
        ctx.checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED

    /**
     * Cached: the inbox asks for every conversation (thousands on a large inbox), and each permission
     * check is a call into the system. Refreshed by [refreshPermission] (on resume) and [invalidate].
     */
    @Volatile
    private var grantedCache: Boolean? = null
    private fun granted(): Boolean = grantedCache ?: checkGranted().also { grantedCache = it }

    private fun entry(address: String): Entry? {
        if (!granted()) return null
        val key = keyOf(address) ?: return null
        return directory()[key]
    }

    fun nameFor(address: String): String? = entry(address)?.name

    fun displayName(address: String): String = nameFor(address) ?: address

    /** Contact photo thumbnail (as saved in Google/phone contacts) for a number, if it has one. */
    fun photoFor(address: String): Uri? = entry(address)?.photo?.let(Uri::parse)

    fun isSavedContact(address: String): Boolean = nameFor(address) != null

    /** Loads the contacts list now (in parallel with other startup reads) instead of on first lookup. */
    fun prefetch() { if (granted()) directory() }

    private val manualInvalidations = MutableStateFlow(0)
    @Volatile private var lastGranted: Boolean? = null

    /** Cheap; call on resume. Recomputes only if the contacts permission was granted or revoked. */
    fun refreshPermission() {
        val granted = checkGranted()
        grantedCache = granted
        if (lastGranted != null && lastGranted != granted) invalidate()
        lastGranted = granted
    }

    /** Call after the contacts permission changes; names and "saved contact" checks are recomputed. */
    fun invalidate() {
        directory = null
        grantedCache = null
        // Keys depend on the SIM's country: read it again (a new SIM) and drop keys made with the old one.
        homeIsoCache = null
        keys.clear()
        manualInvalidations.value++
    }

    /** Emits now and whenever contacts (or our permission to read them) change. */
    @OptIn(FlowPreview::class)
    fun changes(): Flow<Unit> = combine(contactsObserver().debounceAfterFirst(500.milliseconds), manualInvalidations) { _, _ -> }

    private fun contactsObserver(): Flow<Unit> = callbackFlow {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) { directory = null; trySend(Unit) }
        }
        // Without READ_CONTACTS, registering throws SecurityException. Then we just don't watch;
        // invalidate() (called when the permission is granted) refreshes instead.
        val registered = runCatching {
            ctx.contentResolver.registerContentObserver(ContactsContract.Contacts.CONTENT_URI, true, observer)
        }.isSuccess
        trySend(Unit)
        awaitClose { if (registered) ctx.contentResolver.unregisterContentObserver(observer) }
    }

    private companion object {
        const val MAX_CACHED_KEYS = 20_000
    }
}
