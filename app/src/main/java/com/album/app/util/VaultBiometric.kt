package com.album.app.util

import android.content.Context
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.CancellationSignal

/**
 * Fingerprint (or other strong biometric) for the private vault, through the phone's own prompt. It is a shortcut for the
 * pattern, not a replacement: the pattern always keeps working.
 */
object VaultBiometric {
    /** True when the phone has a fingerprint sensor and at least one fingerprint is enrolled. */
    fun available(ctx: Context): Boolean = try {
        ctx.getSystemService(BiometricManager::class.java)
            ?.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG) == BiometricManager.BIOMETRIC_SUCCESS
    } catch (_: Throwable) {
        false
    }

    /** Shows the system fingerprint dialog. [onSuccess] runs on a good fingerprint; [onDone] when it is cancelled or fails for good. */
    fun prompt(
        ctx: Context, title: String, subtitle: String, cancelText: String,
        onSuccess: () -> Unit, onDone: () -> Unit = {},
    ): CancellationSignal? = try {
        val exec = ctx.mainExecutor
        val dialog = BiometricPrompt.Builder(ctx)
            .setTitle(title)
            .setSubtitle(subtitle)
            .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
            .setNegativeButton(cancelText, exec) { _, _ -> onDone() }
            .build()
        val signal = CancellationSignal()
        dialog.authenticate(signal, exec, object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) { onSuccess() }
            override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) { onDone() }
        })
        signal
    } catch (_: Throwable) {
        onDone()
        null
    }
}
