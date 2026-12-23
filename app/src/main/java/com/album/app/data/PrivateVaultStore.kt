package com.album.app.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID

/** Private media storage. Files are moved into app-internal storage and are not indexed by MediaStore. */
class PrivateVaultStore(context: Context) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("private_vault", Context.MODE_PRIVATE)
    private val dir = File(app.filesDir, "private_vault").apply { mkdirs() }

    data class Entry(val id: String, val name: String, val fileName: String, val originalPath: String, val isVideo: Boolean)

    fun isEnabled() = prefs.getBoolean("enabled", false)
    fun setEnabled(value: Boolean) { prefs.edit().putBoolean("enabled", value).apply() }
    fun hasPattern() = prefs.getString("pattern_hash", null) != null && prefs.getString("pattern_salt", null) != null
    fun clearPattern() { prefs.edit().remove("pattern_hash").remove("pattern_salt").apply() }
    fun setPattern(nodes: List<Int>) {
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        prefs.edit().putString("pattern_salt", Base64.getEncoder().encodeToString(salt))
            .putString("pattern_hash", derive(nodes, salt)).apply()
    }
    fun checkPattern(nodes: List<Int>): Boolean {
        val salt = runCatching { Base64.getDecoder().decode(prefs.getString("pattern_salt", null) ?: return false) }.getOrNull() ?: return false
        return prefs.getString("pattern_hash", null) == derive(nodes, salt)
    }
    private fun derive(nodes: List<Int>, salt: ByteArray): String {
        val spec = PBEKeySpec(("album-vault:" + nodes.joinToString(",")).toCharArray(), salt, 120_000, 256)
        return try { Base64.getEncoder().encodeToString(SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded) }
        finally { spec.clearPassword() }
    }

    @Synchronized fun entries(): List<Entry> {
        val a = runCatching { JSONArray(prefs.getString("entries", "[]")) }.getOrDefault(JSONArray())
        return (0 until a.length()).mapNotNull { i -> runCatching {
            val o = a.getJSONObject(i)
            Entry(o.getString("id"), o.getString("name"), o.getString("file"), o.getString("original"), o.getBoolean("video"))
        }.getOrNull() }.filter { File(dir, it.fileName).exists() }
    }

    @Synchronized fun add(media: Media): Boolean {
        if (!isEnabled()) return false
        val source = File(media.path)
        if (!source.isFile || !source.canRead()) return false
        val id = UUID.randomUUID().toString()
        val targetName = "$id-${media.name.replace(Regex("[^A-Za-z0-9._-]"), "_")}"
        val target = File(dir, targetName)
        return try {
            source.copyTo(target, overwrite = false)
            if (!target.exists() || target.length() != source.length()) { target.delete(); return false }
            if (!source.delete()) { target.delete(); return false }
            val list = entries() + Entry(id, media.name, targetName, media.path, media.isVideo)
            saveEntries(list)
            true
        } catch (_: Exception) { target.delete(); false }
    }

    @Synchronized fun restore(entry: Entry): Boolean {
        val source = File(dir, entry.fileName)
        val destination = File(entry.originalPath)
        return try {
            destination.parentFile?.mkdirs()
            val dest = if (destination.exists()) File(destination.parentFile, "restored_${destination.name}") else destination
            source.copyTo(dest, overwrite = false)
            if (dest.length() != source.length()) { dest.delete(); return false }
            source.delete()
            saveEntries(entries().filterNot { it.id == entry.id })
            true
        } catch (_: Exception) { false }
    }

    private fun saveEntries(list: List<Entry>) {
        val a = JSONArray()
        list.forEach { e -> a.put(JSONObject().put("id", e.id).put("name", e.name).put("file", e.fileName)
            .put("original", e.originalPath).put("video", e.isVideo)) }
        prefs.edit().putString("entries", a.toString()).apply()
    }
}
