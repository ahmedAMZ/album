package com.album.app.util

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSpec
import com.album.app.data.Vault
import java.io.IOException
import java.io.InputStream

/**
 * Lets the video player read a video straight out of the vault: bytes are decrypted on the fly while the player reads
 * them, and seeking works (a new read starts at the right place), so nothing readable is ever written to disk.
 * Addresses look like "vault://<id>".
 */
@androidx.annotation.OptIn(UnstableApi::class)
class VaultDataSource : BaseDataSource(false) {
    private var stream: InputStream? = null
    private var source: Uri? = null
    private var remaining = 0L
    private var started = false

    override fun open(dataSpec: DataSpec): Long {
        source = dataSpec.uri
        transferInitializing(dataSpec)
        val id = dataSpec.uri.host ?: dataSpec.uri.schemeSpecificPart.trim('/')
        val file = Vault.binFile(id)
        if (!file.exists()) throw IOException("vault file missing")
        val total = file.length() - 16
        val pos = dataSpec.position
        if (pos > total) throw IOException("position beyond the end")
        stream = Vault.openDecrypted(file, pos)
        remaining = if (dataSpec.length != C.LENGTH_UNSET.toLong()) minOf(dataSpec.length, total - pos) else total - pos
        started = true
        transferStarted(dataSpec)
        return remaining
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (remaining == 0L) return C.RESULT_END_OF_INPUT
        val n = stream?.read(buffer, offset, minOf(length.toLong(), remaining).toInt()) ?: return C.RESULT_END_OF_INPUT
        if (n < 0) return C.RESULT_END_OF_INPUT
        remaining -= n
        bytesTransferred(n)
        return n
    }

    override fun getUri(): Uri? = source

    override fun close() {
        try {
            stream?.close()
        } finally {
            stream = null
            source = null
            if (started) { started = false; transferEnded() }
        }
    }
}
