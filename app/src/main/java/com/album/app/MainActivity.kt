package com.album.app

import com.album.app.ui.AppLock
import com.album.app.ui.AppLockScreen
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import android.content.Context
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.album.app.ui.AlbumRoot
import com.album.app.ui.MainViewModel
import com.album.app.ui.PermissionScreen
import com.album.app.ui.UpdatePrompt
import com.album.app.ui.WelcomeScreen
import com.album.app.ui.theme.AlbumTheme
import com.album.app.util.hasMediaPermission
import com.album.app.util.mediaPermissions

class MainActivity : ComponentActivity() {
    private val vm: MainViewModel by viewModels()

    // Background thumbnail building steps aside while the gallery is on screen.
    override fun onStart() {
        super.onStart()
        AppLock.returned()
        com.album.app.util.AppState.foreground = true
    }

    override fun onStop() {
        com.album.app.util.AppState.foreground = false
        if (!isChangingConfigurations) AppLock.left()
        super.onStop()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        AppLock.init(this)
        setContent {
            AlbumTheme {
                var granted by remember { mutableStateOf(hasMediaPermission()) }
                val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
                    granted = hasMediaPermission()
                }
                LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { granted = hasMediaPermission() }
                LaunchedEffect(granted) { if (granted) vm.refresh() }

                // The welcome / permissions page is shown only the very first time the app is opened.
                val ctx = LocalContext.current
                val prefs = remember { ctx.getSharedPreferences("app", Context.MODE_PRIVATE) }
                var welcomeDone by remember { mutableStateOf(prefs.getBoolean("welcome_done", false)) }

                when {
                    !welcomeDone -> WelcomeScreen(onDone = {
                        // the welcome page already offered "All files access", so do not ask again right after it
                        prefs.edit().putBoolean("welcome_done", true).putBoolean("asked_all_files", true).apply()
                        welcomeDone = true
                    })
                    granted -> {
                        // nothing is drawn before the first unlock; later locks cover the gallery and keep its state
                        var opened by remember { mutableStateOf(!AppLock.locked) }
                        if (!AppLock.locked) opened = true
                        if (opened) {
                            AlbumRoot(vm)
                            UpdatePrompt()      // looks for a new version a few seconds after the gallery opened
                        }
                        if (AppLock.locked) AppLockScreen(onBack = { moveTaskToBack(true) })
                        // no picture of the gallery in the recent apps list while the lock is on
                        LaunchedEffect(AppLock.enabled) {
                            if (android.os.Build.VERSION.SDK_INT >= 33) setRecentsScreenshotEnabled(!AppLock.enabled)
                        }
                    }
                    else -> PermissionScreen { launcher.launch(mediaPermissions) }
                }
            }
        }
    }
}
