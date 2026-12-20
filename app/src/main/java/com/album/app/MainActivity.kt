package com.album.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.album.app.ui.AlbumRoot
import com.album.app.ui.MainViewModel
import com.album.app.ui.PermissionScreen
import com.album.app.ui.theme.AlbumTheme
import com.album.app.util.hasMediaPermission
import com.album.app.util.mediaPermissions

class MainActivity : ComponentActivity() {
    private val vm: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            AlbumTheme {
                var granted by remember { mutableStateOf(hasMediaPermission()) }
                val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
                    granted = hasMediaPermission()
                }
                LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { granted = hasMediaPermission() }
                LaunchedEffect(granted) { if (granted) vm.refresh() }

                if (granted) AlbumRoot(vm) else PermissionScreen { launcher.launch(mediaPermissions) }
            }
        }
    }
}
