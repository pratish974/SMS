package com.dns.sms.data

import android.content.Context
import androidx.core.content.edit
import net.zetetic.database.sqlcipher.SQLiteDatabase
import java.io.File
import java.io.RandomAccessFile
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * Skips SQLCipher's key derivation on every app start (perf 2026-12-12: ~450 ms of the ~580 ms the
 * database took to open on a 10-lakh-SMS emulator).
 *
 * SQLCipher turns the passphrase into the real 256-bit key with PBKDF2-HMAC-SHA512 (256,000 rounds,
 * salted with the file's first 16 bytes). Done once in the background, that key plus the salt can be
 * handed to SQLCipher directly as a "raw key", which opens the same file without the derivation.
 * The raw key is stored wrapped by the same Keystore key as the passphrase, and only after it has
 * been proven to open the database. The passphrase stays the source of truth: if the file is
 * replaced (new salt) or anything doesn't match, the passphrase is used again.
 */
internal object DatabaseFastKey {
    private const val PREFS = "db_key"
    private const val KEY_RAW = "raw_wrapped"
    private const val KEY_SALT = "raw_salt"
    private const val SALT_BYTES = 16

    // SQLCipher 4 defaults (this app never changes them).
    private const val KDF_ITERATIONS = 256_000
    private const val KEY_BITS = 256

    /** The raw-key form for [file] if one was verified for this exact file; null otherwise. */
    fun keyFor(ctx: Context, file: File): ByteArray? = runCatching {
        val sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val salt = sp.getString(KEY_SALT, null) ?: return null
        val wrapped = sp.getString(KEY_RAW, null) ?: return null
        if (salt != readSaltHex(file)) return null
        rawKeyString(DatabaseKey.unwrapRaw(wrapped), salt).toByteArray()
    }.getOrNull()

    /**
     * Derives and stores the raw key for [file] (slow: run off the main thread, once). Does nothing
     * if one is already stored for this file.
     */
    fun prepare(ctx: Context, file: File, passphrase: String) {
        runCatching {
            val salt = readSaltHex(file) ?: return
            val sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            if (sp.getString(KEY_SALT, null) == salt && sp.getString(KEY_RAW, null) != null) return
            val spec = PBEKeySpec(passphrase.toCharArray(), hexToBytes(salt), KDF_ITERATIONS, KEY_BITS)
            val keyHex = bytesToHex(SecretKeyFactory.getInstance("PBKDF2WithHmacSHA512").generateSecret(spec).encoded)
            spec.clearPassword()
            if (!opens(file, rawKeyString(keyHex, salt))) return
            sp.edit(commit = true) {
                putString(KEY_RAW, DatabaseKey.wrapRaw(keyHex))
                putString(KEY_SALT, salt)
            }
        }
    }

    /** Forget the stored raw key (e.g. it stopped working); the passphrase is used from then on. */
    fun clear(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit(commit = true) {
        remove(KEY_RAW); remove(KEY_SALT)
    }

    private fun opens(file: File, rawKey: String): Boolean = runCatching {
        SQLiteDatabase.openDatabase(file.absolutePath, rawKey.toByteArray(), null, SQLiteDatabase.OPEN_READONLY, null, null).use { db ->
            db.rawQuery("SELECT count(*) FROM sqlite_master", null).use { it.moveToFirst() }
        }
    }.getOrDefault(false)

    private fun rawKeyString(keyHex: String, saltHex: String) = "x'$keyHex$saltHex'"

    private fun readSaltHex(file: File): String? {
        if (!file.exists() || file.length() < SALT_BYTES) return null
        val salt = ByteArray(SALT_BYTES)
        RandomAccessFile(file, "r").use { it.readFully(salt) }
        return bytesToHex(salt)
    }

    private fun bytesToHex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
    private fun hexToBytes(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
}
