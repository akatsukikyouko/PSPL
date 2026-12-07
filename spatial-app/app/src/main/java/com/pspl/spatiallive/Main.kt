package com.pspl.spatiallive

import androidx.compose.ui.unit.dp
import com.pico.spatial.ui.design.PicoTheme
import com.pico.spatial.ui.foundation.dsl.DefaultWindowContainer
import com.pico.spatial.ui.foundation.dsl.Form
import com.pico.spatial.ui.foundation.dsl.Placement
import com.pico.spatial.ui.foundation.dsl.SpatialAppScope
import com.pico.spatial.ui.foundation.dsl.Stage
import com.pico.spatial.ui.foundation.dsl.WindowContainer
import com.pico.spatial.ui.foundation.dsl.WindowContainerSize
import com.pspl.spatiallive.content.VrmAvatarWindow
import com.pspl.spatiallive.content.ChatWindow
import com.pspl.spatiallive.content.AvatarLibraryWindow
import com.pspl.spatiallive.content.AnimatedStudioWindow
import com.pspl.spatiallive.content.ConnectionsWindow
import com.pspl.spatiallive.content.DebugWindow
import com.pspl.spatiallive.content.Live2dWindow
import com.pspl.spatiallive.content.StudioBar
import com.pspl.spatiallive.content.StudioState
import com.pspl.spatiallive.content.MotionCaptureStage

internal const val avatarId = "pspl-avatar"
internal const val live2dId = "pspl-live2d"
internal const val chatId = "pspl-chat"
internal const val libraryId = "pspl-library"
internal const val connectionId = "pspl-connect"
internal const val debugId = "pspl-debug"
internal const val trackingStageId = "pspl-tracking"
internal const val firstPersonHandsStageId = "pspl-first-person-hands"
internal val avatarWindowDepth = 460.dp
private const val controlsId = "pspl-controls"

fun mainApp(scope: SpatialAppScope) {
    val state = StudioState()
    with(scope) {
        DefaultWindowContainer {
            PicoTheme { AnimatedStudioWindow(state, controlsId) { StudioBar(state) } }
        }
        WindowContainer(libraryId, Form.Planar, defaultSize = WindowContainerSize(460.dp, 580.dp)) {
            PicoTheme { AnimatedStudioWindow(state, libraryId) { AvatarLibraryWindow(state) } }
        }
        WindowContainer(connectionId, Form.Planar, defaultSize = WindowContainerSize(440.dp, 520.dp)) {
            PicoTheme { AnimatedStudioWindow(state, connectionId) { ConnectionsWindow(state) } }
        }
        WindowContainer(debugId, Form.Planar, defaultSize = WindowContainerSize(460.dp, 450.dp)) {
            PicoTheme { AnimatedStudioWindow(state, debugId) { DebugWindow(state) } }
        }
        Stage(id = trackingStageId) {
            PicoTheme { MotionCaptureStage(state) }
        }
        Stage(id = firstPersonHandsStageId) {
            PicoTheme { MotionCaptureStage(state, firstPersonHands = true) }
        }
        WindowContainer(
            id = avatarId, form = Form.Volumetric,
            defaultSize = WindowContainerSize(width = 480.dp, height = 580.dp, depth = avatarWindowDepth),
            enableMaterialBackground = false,
            placement = {
                containers.firstOrNull { it.id == controlsId }?.let {
                    Placement.left(it, 54.dp)
                } ?: Placement.none()
            },
        ) {
            PicoTheme { AnimatedStudioWindow(state, avatarId) { VrmAvatarWindow(state) } }
        }
        WindowContainer(
            id = live2dId, form = Form.Planar,
            defaultSize = WindowContainerSize(width = 400.dp, height = 580.dp),
            enableMaterialBackground = false,
            placement = {
                containers.firstOrNull { it.id == controlsId }?.let {
                    Placement.left(it, 54.dp)
                } ?: Placement.none()
            },
        ) {
            PicoTheme { AnimatedStudioWindow(state, live2dId) { Live2dWindow(state) } }
        }
        WindowContainer(
            id = chatId, form = Form.Planar,
            defaultSize = WindowContainerSize(width = 314.dp, height = 476.dp),
            enableMaterialBackground = false,
            placement = {
                containers.firstOrNull { it.id == controlsId }?.let {
                    Placement.right(it, 54.dp)
                } ?: Placement.none()
            },
        ) {
            PicoTheme { AnimatedStudioWindow(state, chatId) { ChatWindow(state) } }
        }
    }
}
