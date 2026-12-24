package com.album.app.ui

import android.content.Context
import android.content.SharedPreferences
import android.os.CancellationSignal
import android.os.SystemClock
import android.util.Base64
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Fingerprint
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.album.app.R
import com.album.app.util.VaultBiometric
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/** The lock of the whole app. Separate from the vault: it has its own pattern, stored only as a salted slow hash. */
object AppLock {
    private const val GRACE_MS = 15_000L        // so that sharing or picking a photo does not ask again
    private lateinit var prefs: SharedPreferences
    var enabled by mutableStateOf(false)
        private set
    var biometric by mutableStateOf(false)
        private set
    var locked by mutableStateOf(false)
        private set
    private var leftAt = 0L

    fun init(ctx: Context) {
        if (::prefs.isInitialized) return
        prefs = ctx.applicationContext.getSharedPreferences("app_lock", Context.MODE_PRIVATE)
        enabled = prefs.contains("hash")
        biometric = prefs.getBoolean("biometric", false)
        locked = enabled
    }

    fun left() { leftAt = SystemClock.elapsedRealtime() }
    fun returned() {
        if (enabled && leftAt > 0 && SystemClock.elapsedRealtime() - leftAt > GRACE_MS) locked = true
        leftAt = 0
    }
    fun unlock() { locked = false }

    private fun hash(p: List<Int>, salt: ByteArray) = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        .generateSecret(PBEKeySpec(p.joinToString("").toCharArray(), salt, 20_000, 256)).encoded

    fun setPattern(p: List<Int>) {
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        prefs.edit()
            .putString("salt", Base64.encodeToString(salt, Base64.NO_WRAP))
            .putString("hash", Base64.encodeToString(hash(p, salt), Base64.NO_WRAP))
            .putInt("fails", 0).putLong("until", 0).apply()
        enabled = true
    }

    /** Slow on purpose: call off the main thread. Every fifth wrong try makes the user wait longer. */
    fun check(p: List<Int>): Boolean {
        if (waitSeconds() > 0) return false
        val salt = Base64.decode(prefs.getString("salt", "") ?: "", Base64.NO_WRAP)
        val want = Base64.decode(prefs.getString("hash", "") ?: "", Base64.NO_WRAP)
        val ok = MessageDigest.isEqual(hash(p, salt), want)
        val fails = if (ok) 0 else prefs.getInt("fails", 0) + 1
        val e = prefs.edit().putInt("fails", fails)
        if (fails > 0 && fails % 5 == 0) e.putLong("until", System.currentTimeMillis() + 30_000L * (fails / 5))
        e.apply()
        return ok
    }

    fun waitSeconds(): Long = ((prefs.getLong("until", 0) - System.currentTimeMillis() + 999) / 1000).coerceAtLeast(0)

    fun useBiometric(on: Boolean) { biometric = on; prefs.edit().putBoolean("biometric", on).apply() }

    fun disable() {
        prefs.edit().clear().apply()
        enabled = false; biometric = false; locked = false
    }
}

/**
 * Draws a pattern and reports it. With [verify] the current pattern must be right first; with [create] a new one
 * is then drawn twice.
 */
@Composable
private fun PatternSteps(verify: Boolean, create: Boolean, onDone: () -> Unit) {
    val scope = rememberCoroutineScope()
    var verified by remember { mutableStateOf(!verify) }
    var first by remember { mutableStateOf<List<Int>?>(null) }
    var message by remember { mutableStateOf<Int?>(null) }
    var wait by remember { mutableLongStateOf(0L) }
    var reset by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }

    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
        val title = message ?: when {
            !verified -> R.string.lock_draw
            first == null -> R.string.lock_new
            else -> R.string.lock_again
        }
        Text(if (wait > 0) stringResource(R.string.lock_wait, wait) else stringResource(title), style = MaterialTheme.typography.titleMedium)
        PatternLock(Modifier.widthIn(max = 300.dp).fillMaxWidth(), error = message != null, enabled = !busy, resetKey = reset,
            onStart = { message = null; wait = 0 }) { p ->
            if (!verified) {
                busy = true
                scope.launch {
                    val ok = withContext(Dispatchers.Default) { AppLock.check(p) }
                    busy = false; reset++
                    if (!ok) { wait = AppLock.waitSeconds(); message = R.string.lock_wrong }
                    else if (create) verified = true
                    else onDone()
                }
            } else {
                reset++
                val previous = first
                if (p.size < 4) message = R.string.lock_short
                else if (previous == null) first = p
                else if (previous == p) { AppLock.setPattern(p); onDone() }
                else { first = null; message = R.string.lock_mismatch }
            }
        }
    }
}

/** Covers everything, open dialogs included, until the pattern or the fingerprint is given. */
@Composable
fun AppLockScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val title = stringResource(R.string.app_lock)
    val cancel = stringResource(R.string.cancel)
    var signal by remember { mutableStateOf<CancellationSignal?>(null) }
    val canUseFinger = AppLock.biometric && VaultBiometric.available(ctx)
    fun finger() {
        signal?.cancel()
        signal = VaultBiometric.prompt(ctx, title, "", cancel, onSuccess = { AppLock.unlock() })
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { if (canUseFinger) finger() }
    DisposableEffect(Unit) { onDispose { signal?.cancel() } }

    Dialog(onDismissRequest = onBack, properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false, decorFitsSystemWindows = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.safeDrawingPadding().padding(24.dp), Arrangement.Center, Alignment.CenterHorizontally) {
                Icon(Icons.Outlined.Lock, null, Modifier.size(40.dp), tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.height(16.dp))
                PatternSteps(verify = true, create = false) { AppLock.unlock() }
                if (canUseFinger) IconButton({ finger() }) { Icon(Icons.Outlined.Fingerprint, title, Modifier.size(36.dp)) }
            }
        }
    }
}

/** The rows in the settings. Every change of an existing lock asks for the current pattern first. */
@Composable
fun AppLockSettings() {
    val ctx = LocalContext.current
    remember { AppLock.init(ctx) }
    var turningOff by remember { mutableStateOf<Boolean?>(null) }     // non-null while the pattern dialog is open
    ListItem(
        colors = ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent),
        leadingContent = { Icon(Icons.Outlined.Lock, null, tint = MaterialTheme.colorScheme.primary) },
        headlineContent = { Text(stringResource(R.string.app_lock)) },
        supportingContent = {
            Column {
                Text(stringResource(R.string.app_lock_body))
                if (AppLock.enabled) TextButton({ turningOff = false }) { Text(stringResource(R.string.lock_change)) }
            }
        },
        trailingContent = { Switch(AppLock.enabled, { on -> turningOff = !on }) },
    )
    if (AppLock.enabled && VaultBiometric.available(ctx)) {
        ListItem(
            colors = ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent),
            leadingContent = { Icon(Icons.Outlined.Fingerprint, null, tint = MaterialTheme.colorScheme.primary) },
            headlineContent = { Text(stringResource(R.string.lock_finger)) },
            trailingContent = { Switch(AppLock.biometric, { AppLock.useBiometric(it) }) },
        )
    }
    turningOff?.let { off ->
        AlertDialog(
            onDismissRequest = { turningOff = null },
            text = {
                PatternSteps(verify = AppLock.enabled, create = !off) {
                    if (off) AppLock.disable()
                    turningOff = null
                }
            },
            confirmButton = { TextButton({ turningOff = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}
