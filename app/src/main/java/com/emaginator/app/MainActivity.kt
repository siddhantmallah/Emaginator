package com.emaginator.app

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.core.content.IntentCompat
import com.emaginator.app.ui.EmaginatorApp
import com.emaginator.app.ui.theme.EmaginatorTheme
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

/** Where the app should start when launched from another app. */
sealed interface LaunchTarget {
    data object Home : LaunchTarget
    data object Camera : LaunchTarget
    data class Edit(val uri: Uri) : LaunchTarget
}

/** Small process-wide event bus (hardware shutter keys, launch intents). */
object AppEvents {
    private val _shutter = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val shutter: SharedFlow<Unit> = _shutter.asSharedFlow()

    @Volatile var cameraActive = false

    private val _launch = MutableStateFlow<LaunchTarget?>(null)
    val launch: StateFlow<LaunchTarget?> = _launch.asStateFlow()

    fun pressShutter() = _shutter.tryEmit(Unit)
    fun launch(target: LaunchTarget?) { _launch.value = target }
    fun consumeLaunch() { _launch.value = null }
}

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        com.emaginator.app.imaging.PersonSegmenter.init(applicationContext)
        if (savedInstanceState == null) handleIntent(intent)
        // Make sure the on-device subject segmentation model (portrait blur) is ready.
        runCatching {
            val seg = com.google.mlkit.vision.segmentation.subject.SubjectSegmentation.getClient(
                com.google.mlkit.vision.segmentation.subject.SubjectSegmenterOptions.Builder().enableForegroundConfidenceMask().build()
            )
            com.google.android.gms.common.moduleinstall.ModuleInstall.getClient(this).installModules(
                com.google.android.gms.common.moduleinstall.ModuleInstallRequest.newBuilder().addApi(seg).build()
            )
        }
        setContent {
            EmaginatorTheme {
                EmaginatorApp()
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        intent ?: return
        val target: LaunchTarget? = when (intent.action) {
            Intent.ACTION_SEND -> IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
                ?.let { LaunchTarget.Edit(it) }
            Intent.ACTION_EDIT, Intent.ACTION_VIEW -> intent.data?.let { LaunchTarget.Edit(it) }
            MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA -> LaunchTarget.Camera
            else -> null
        }
        if (target != null) AppEvents.launch(target)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        val shutterKey = keyCode == KeyEvent.KEYCODE_VOLUME_DOWN ||
            keyCode == KeyEvent.KEYCODE_VOLUME_UP ||
            keyCode == KeyEvent.KEYCODE_CAMERA
        if (shutterKey && AppEvents.cameraActive) {
            if (event?.repeatCount == 0) AppEvents.pressShutter()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }
}
