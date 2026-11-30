package com.emaginator.app.ui

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import com.emaginator.app.AppEvents
import com.emaginator.app.LaunchTarget
import com.emaginator.app.ui.camera.CameraScreen
import com.emaginator.app.ui.editor.EditorScreen
import com.emaginator.app.ui.home.HomeScreen
import com.emaginator.app.ui.theme.Palette
import com.emaginator.app.video.ReframeScreen

sealed interface Screen {
    data object Home : Screen
    data object Camera : Screen
    data class Editor(val uri: Uri) : Screen
    data class Reframe(val uri: Uri) : Screen
}

@Composable
fun EmaginatorApp() {
    val stack = remember { mutableStateListOf<Screen>(Screen.Home) }
    val launch by AppEvents.launch.collectAsState()

    fun push(s: Screen) { stack.add(s) }
    fun pop() { if (stack.size > 1) stack.removeAt(stack.lastIndex) }

    LaunchedEffect(launch) {
        when (val t = launch) {
            is LaunchTarget.Edit -> { stack.removeAll { it is Screen.Editor }; push(Screen.Editor(t.uri)) }
            LaunchTarget.Camera -> if (stack.last() != Screen.Camera) push(Screen.Camera)
            else -> Unit
        }
        if (launch != null) AppEvents.consumeLaunch()
    }

    BackHandler(enabled = stack.size > 1) { pop() }

    Box(Modifier.fillMaxSize().background(Palette.Ink)) {
        AnimatedContent(
            targetState = stack.last(),
            transitionSpec = {
                (fadeIn(tween(260)) + scaleIn(tween(260), initialScale = 0.97f)) togetherWith fadeOut(tween(180))
            },
            label = "screen",
        ) { screen ->
            when (screen) {
                Screen.Home -> HomeScreen(
                    onOpenCamera = { push(Screen.Camera) },
                    onEditPhoto = { push(Screen.Editor(it)) },
                    onReframeVideo = { push(Screen.Reframe(it)) },
                )
                Screen.Camera -> CameraScreen(
                    onClose = { pop() },
                    onOpenEditor = { push(Screen.Editor(it)) },
                    onOpenReframe = { push(Screen.Reframe(it)) },
                )
                is Screen.Editor -> EditorScreen(
                    uri = screen.uri,
                    onClose = { pop() },
                )
                is Screen.Reframe -> ReframeScreen(
                    uri = screen.uri,
                    onClose = { pop() },
                )
            }
        }
    }
}
