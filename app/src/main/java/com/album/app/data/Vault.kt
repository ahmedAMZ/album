package com.album.app.data

import android.content.ContentValues
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.provider.MediaStore
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.LruCache
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.album.app.util.ExifUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.math.BigInteger
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.CipherInputStream
import javax.crypto.CipherOutputStream
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/** One picture or video inside the private vault (the file itself is encrypted on disk; this is its description). */
data class VaultItem(
    val id: String,
    val name: String,
    val mime: String,
    val size: Long,
    val taken: Long,
    val isVideo: Boolean,
    val width: Int,
    val height: Int,
    val durationMs: Long,
    /** Folder it came from (shown to the user). */
    val folder: String,
    /** "DCIM/Camera/" style folder it was taken from, used to put it back where it was. */
    val relDir: String,
    val added: Long,
)

/**
 * The private vault.
 *
 * - Every file is encrypted with AES-256 (CTR mode, a fresh random IV per file, so a video can still be played and
 *   searched without decrypting all of it). It is stored in the app's private folder, never in the gallery.
 * - The list of what is inside (names, dates, ...) is itself encrypted (AES-GCM) in one index file.
 * - The encryption key is random and is kept sealed by a key inside the Android Keystore of this phone, so it can not be
 *   read out of the app.
 * - The pattern only decides who may OPEN the vault. It is stored as a salted, slow hash (never the pattern itself) with a
 *   growing waiting time after wrong attempts.
 */
object Vault {
    private lateinit var app: Context
    private lateinit var prefs: SharedPreferences

    var enabled by mutableStateOf(false)
        private set
    var hasPattern by mutableStateOf(false)
        private set
    var unlocked by mutableStateOf(false)
        private set
    /** Opening the vault with a fingerprint as well as with the pattern. */
    var biometric by mutableStateOf(false)
        private set

    val items = mutableStateListOf<VaultItem>()
    private var loaded = false
    private var master: SecretKey? = null
    private val rnd = SecureRandom()
    private val thumbCache = object : LruCache<String, Bitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    fun init(ctx: Context) {
        app = ctx.applicationContext
        prefs = app.getSharedPreferences("vault", Context.MODE_PRIVATE)
        enabled = prefs.getBoolean("enabled", false)
        hasPattern = prefs.contains("hash")
        biometric = prefs.getBoolean("bio", false)
    }

    fun setBiometric(on: Boolean) {
        prefs.edit().putBoolean("bio", on).apply()
        biometric = on
    }

    fun setEnabled(on: Boolean) {
        prefs.edit().putBoolean("enabled", on).apply()
        enabled = on
        if (!on) lock()
    }

    // ------------------------------------------------------------------------------------------ keys

    private const val KS_ALIAS = "album_vault_wrap"

    private fun wrapKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(KS_ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(KS_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return gen.generateKey()
    }

    @Synchronized
    private fun masterKey(): SecretKey {
        master?.let { return it }
        val stored = prefs.getString("mk", null)
        val key: SecretKey
        if (stored != null) {
            val raw = Base64.decode(stored, Base64.NO_WRAP)
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, wrapKey(), GCMParameterSpec(128, raw.copyOfRange(0, 12)))
            key = SecretKeySpec(c.doFinal(raw, 12, raw.size - 12), "AES")
        } else {
            val k = ByteArray(32).also { rnd.nextBytes(it) }
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.ENCRYPT_MODE, wrapKey())
            val sealed = c.iv + c.doFinal(k)
            prefs.edit().putString("mk", Base64.encodeToString(sealed, Base64.NO_WRAP)).apply()
            key = SecretKeySpec(k, "AES")
        }
        master = key
        return key
    }

    private fun gcmEncrypt(plain: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, masterKey())
        return c.iv + c.doFinal(plain)
    }

    private fun gcmDecrypt(data: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, masterKey(), GCMParameterSpec(128, data.copyOfRange(0, 12)))
        return c.doFinal(data, 12, data.size - 12)
    }

    /** AES-CTR positioned at 16-byte block number [block]: this is what allows seeking inside an encrypted video. */
    private fun ctr(mode: Int, iv: ByteArray, block: Long): Cipher {
        val sum = BigInteger(1, iv).add(BigInteger.valueOf(block)).mod(BigInteger.ONE.shiftLeft(128)).toByteArray()
        val real = ByteArray(16)
        if (sum.size >= 16) System.arraycopy(sum, sum.size - 16, real, 0, 16)
        else System.arraycopy(sum, 0, real, 16 - sum.size, sum.size)
        val c = Cipher.getInstance("AES/CTR/NoPadding")
        c.init(mode, masterKey(), IvParameterSpec(real))
        return c
    }

    // ------------------------------------------------------------------------------------------ files

    private fun dir(): File = File(app.filesDir, "vault").apply { mkdirs() }
    fun binFile(id: String): File = File(dir(), "$id.bin")
    private fun thumbFile(id: String): File = File(dir(), "$id.t")

    /** Copies [source] encrypted into [file] (16 bytes of IV, then the encrypted bytes). Returns how many bytes were stored. */
    private fun writeEncrypted(file: File, source: InputStream): Long {
        val iv = ByteArray(16).also { rnd.nextBytes(it) }
        var n = 0L
        FileOutputStream(file).use { fos ->
            fos.write(iv)
            CipherOutputStream(fos, ctr(Cipher.ENCRYPT_MODE, iv, 0)).use { out ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val r = source.read(buf)
                    if (r < 0) break
                    out.write(buf, 0, r)
                    n += r
                }
            }
        }
        return n
    }

    /** Opens an encrypted file for reading, decrypting on the fly, starting at plain-text byte [offset]. */
    fun openDecrypted(file: File, offset: Long = 0L): InputStream {
        val fis = FileInputStream(file)
        try {
            val iv = ByteArray(16)
            var got = 0
            while (got < 16) {
                val r = fis.read(iv, got, 16 - got)
                if (r < 0) throw IOException("short file")
                got += r
            }
            val block = offset / 16
            val rem = (offset % 16).toInt()
            if (block > 0) skipFully(fis, block * 16)
            val cis = CipherInputStream(fis, ctr(Cipher.DECRYPT_MODE, iv, block))
            if (rem > 0) skipFully(cis, rem.toLong())
            return cis
        } catch (e: Throwable) {
            try { fis.close() } catch (_: Exception) {}
            throw e
        }
    }

    private fun skipFully(s: InputStream, n: Long) {
        var left = n
        val tmp = ByteArray(4096)
        while (left > 0) {
            val k = s.skip(left)
            if (k > 0) { left -= k; continue }
            val r = s.read(tmp, 0, minOf(tmp.size.toLong(), left).toInt())
            if (r < 0) throw IOException("cannot skip")
            left -= r
        }
    }

    // ------------------------------------------------------------------------------------------ index (what is inside)

    suspend fun ensureLoaded() {
        if (loaded) return
        val list = withContext(Dispatchers.IO) {
            val f = File(dir(), "index.enc")
            if (!f.exists()) emptyList() else try {
                val arr = JSONArray(String(gcmDecrypt(f.readBytes()), Charsets.UTF_8))
                List(arr.length()) { i ->
                    val o = arr.getJSONObject(i)
                    VaultItem(
                        o.getString("id"), o.getString("name"), o.getString("mime"), o.getLong("size"), o.getLong("taken"),
                        o.getBoolean("video"), o.getInt("w"), o.getInt("h"), o.getLong("dur"),
                        o.optString("folder"), o.optString("rel"), o.optLong("added"),
                    )
                }
            } catch (_: Throwable) {
                emptyList()
            }
        }
        withContext(Dispatchers.Main) {
            if (!loaded) { items.clear(); items.addAll(list); loaded = true }
        }
    }

    private fun saveIndexBlocking() {
        val arr = JSONArray()
        items.toList().forEach {
            arr.put(
                JSONObject().put("id", it.id).put("name", it.name).put("mime", it.mime).put("size", it.size)
                    .put("taken", it.taken).put("video", it.isVideo).put("w", it.width).put("h", it.height)
                    .put("dur", it.durationMs).put("folder", it.folder).put("rel", it.relDir).put("added", it.added),
            )
        }
        val enc = gcmEncrypt(arr.toString().toByteArray(Charsets.UTF_8))
        val f = File(dir(), "index.enc")
        val tmp = File(dir(), "index.tmp")
        tmp.writeBytes(enc)
        if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
    }

    // ------------------------------------------------------------------------------------------ add / read / restore / delete

    /**
     * Encrypts [list] into the vault. Returns the ones that are now safely inside (their originals can be removed).
     * A file only counts as added when the number of bytes stored matches the original.
     */
    suspend fun addAll(ctx: Context, list: List<Media>, onProgress: (Int) -> Unit): List<Media> {
        ensureLoaded()
        val done = ArrayList<Media>()
        list.forEachIndexed { i, m ->
            val item = withContext(Dispatchers.IO) { try { encryptOne(ctx, m) } catch (_: Throwable) { null } }
            if (item != null) {
                withContext(Dispatchers.Main) { items.add(item) }
                done.add(m)
            }
            onProgress(i + 1)
        }
        if (done.isNotEmpty()) withContext(Dispatchers.IO) { saveIndexBlocking() }
        return done
    }

    private fun encryptOne(ctx: Context, m: Media): VaultItem? {
        val id = UUID.randomUUID().toString().replace("-", "")
        val bin = binFile(id)
        val stored = ctx.contentResolver.openInputStream(m.uri)?.use { writeEncrypted(bin, it) } ?: return null
        if (m.size > 0 && stored != m.size) { bin.delete(); return null }

        // a small encrypted preview for the vault grid
        try {
            val bmp = if (m.isVideo) videoFrame(ctx, m) else ExifUtil.decodeOriented(ctx, m.uri, 384)
            if (bmp != null) {
                val bos = ByteArrayOutputStream()
                bmp.compress(Bitmap.CompressFormat.JPEG, 80, bos)
                writeEncrypted(thumbFile(id), ByteArrayInputStream(bos.toByteArray()))
            }
        } catch (_: Throwable) {
        }
        return VaultItem(
            id, m.name, m.mime, stored, m.dateTaken, m.isVideo, m.width, m.height, m.durationMs,
            m.bucketName, MediaActions.relativeDir(m.path) ?: "", System.currentTimeMillis(),
        )
    }

    private fun videoFrame(ctx: Context, m: Media): Bitmap? {
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(ctx, m.uri)
            val f = r.getFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC) ?: return null
            val k = 384f / maxOf(f.width, f.height)
            if (k < 1f) Bitmap.createScaledBitmap(f, (f.width * k).toInt().coerceAtLeast(1), (f.height * k).toInt().coerceAtLeast(1), true) else f
        } finally {
            try { r.release() } catch (_: Exception) {}
        }
    }

    /** The decrypted preview of an item (cached while the vault is open). */
    fun thumb(item: VaultItem): Bitmap? {
        thumbCache.get(item.id)?.let { return it }
        val f = thumbFile(item.id)
        if (!f.exists()) return null
        val bmp = try { openDecrypted(f).use { BitmapFactory.decodeStream(it) } } catch (_: Throwable) { null }
        if (bmp != null) thumbCache.put(item.id, bmp)
        return bmp
    }

    /** A picture decrypted into memory, at most [maxSide] pixels on its long side, turned the right way up. */
    fun fullImage(item: VaultItem, maxSide: Int = 2048): Bitmap? = try {
        val bytes = openDecrypted(binFile(item.id)).use { it.readBytes() }
        val b = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, b)
        var sample = 1
        while (maxOf(b.outWidth, b.outHeight) / (sample * 2f) >= maxSide * 0.7f) sample *= 2
        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
        if (bmp == null) null else {
            val o = try {
                android.media.ExifInterface(ByteArrayInputStream(bytes))
                    .getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION, android.media.ExifInterface.ORIENTATION_NORMAL)
            } catch (_: Throwable) { 1 }
            ExifUtil.apply(bmp, o)
        }
    } catch (_: Throwable) {
        null
    }

    /** Puts the file back in the gallery (where it came from if possible) and removes it from the vault. */
    suspend fun restore(ctx: Context, item: VaultItem): Boolean {
        val ok = withContext(Dispatchers.IO) {
            try {
                val rel = when {
                    item.relDir.startsWith("DCIM/") -> item.relDir
                    !item.isVideo && item.relDir.startsWith("Pictures/") -> item.relDir
                    item.isVideo && item.relDir.startsWith("Movies/") -> item.relDir
                    item.isVideo -> "Movies/Restored/"
                    else -> "Pictures/Restored/"
                }
                val coll = if (item.isVideo) MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                else MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                val cv = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, item.name)
                    put(MediaStore.MediaColumns.MIME_TYPE, item.mime)
                    put(MediaStore.MediaColumns.RELATIVE_PATH, rel)
                    if (item.taken > 0) put(MediaStore.MediaColumns.DATE_TAKEN, item.taken)
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
                val uri = ctx.contentResolver.insert(coll, cv) ?: return@withContext false
                ctx.contentResolver.openOutputStream(uri)?.use { out ->
                    openDecrypted(binFile(item.id)).use { it.copyTo(out, 64 * 1024) }
                } ?: return@withContext false
                ctx.contentResolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
                true
            } catch (_: Throwable) {
                false
            }
        }
        if (ok) delete(item)
        return ok
    }

    suspend fun delete(item: VaultItem) {
        withContext(Dispatchers.IO) {
            binFile(item.id).delete()
            thumbFile(item.id).delete()
        }
        withContext(Dispatchers.Main) {
            items.remove(item)
            thumbCache.remove(item.id)
        }
        withContext(Dispatchers.IO) { saveIndexBlocking() }
    }

    // ------------------------------------------------------------------------------------------ pattern and lock

    sealed class Check {
        object Ok : Check()
        object Wrong : Check()
        class Locked(val seconds: Int) : Check()
    }

    private fun hashPattern(p: List<Int>, salt: ByteArray): ByteArray =
        SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            .generateSecret(PBEKeySpec(p.joinToString("").toCharArray(), salt, 20_000, 256)).encoded

    fun setPattern(p: List<Int>) {
        val salt = ByteArray(16).also { rnd.nextBytes(it) }
        prefs.edit()
            .putString("salt", Base64.encodeToString(salt, Base64.NO_WRAP))
            .putString("hash", Base64.encodeToString(hashPattern(p, salt), Base64.NO_WRAP))
            .putInt("fails", 0).putLong("lock_until", 0L)
            .apply()
        hasPattern = true
    }

    /** Checks a drawn pattern. Slow on purpose (and call it off the main thread). Wrong attempts make the waiting time grow. */
    fun check(p: List<Int>): Check {
        val now = System.currentTimeMillis()
        val until = prefs.getLong("lock_until", 0L)
        if (now < until) return Check.Locked(((until - now + 999) / 1000).toInt())
        val salt = Base64.decode(prefs.getString("salt", "") ?: "", Base64.NO_WRAP)
        val want = Base64.decode(prefs.getString("hash", "") ?: "", Base64.NO_WRAP)
        if (want.isNotEmpty() && MessageDigest.isEqual(hashPattern(p, salt), want)) {
            prefs.edit().putInt("fails", 0).putLong("lock_until", 0L).apply()
            return Check.Ok
        }
        val fails = prefs.getInt("fails", 0) + 1
        val e = prefs.edit().putInt("fails", fails)
        if (fails % 5 == 0) e.putLong("lock_until", now + 30_000L * (fails / 5).coerceAtMost(20))
        e.apply()
        return if (fails % 5 == 0) Check.Locked(30 * (fails / 5).coerceAtMost(20)) else Check.Wrong
    }

    suspend fun unlock() {
        ensureLoaded()
        unlocked = true
    }

    fun lock() {
        unlocked = false
        loaded = false
        items.clear()
        thumbCache.evictAll()
    }
}
