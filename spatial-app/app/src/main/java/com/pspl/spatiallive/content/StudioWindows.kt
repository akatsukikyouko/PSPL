package com.pspl.spatiallive.content

import android.content.Context
import android.content.pm.PackageManager
import android.content.res.AssetFileDescriptor
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.snap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.pico.spatial.core.ecs.BlendShapeControllerComponent
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.ModelComponent
import com.pico.spatial.core.ecs.ModelFormat
import com.pico.spatial.core.ecs.OpacityControllerComponent
import com.pico.spatial.core.ecs.TransformComponent
import com.pico.spatial.core.ecs.ViewCoordinateSpace
import com.pico.spatial.core.ecs.event.AnimationEvents
import com.pico.spatial.core.lifecycle.Cancellable
import com.pico.spatial.core.math.EulerAngles
import com.pico.spatial.core.math.Quat
import com.pico.spatial.core.math.Transform
import com.pico.spatial.core.math.Vector3
import com.pico.spatial.ui.design.Button
import com.pico.spatial.ui.design.ButtonDefaults
import com.pico.spatial.ui.design.Icon
import com.pico.spatial.ui.design.IconButton
import com.pico.spatial.ui.design.IconButtonDefaults
import com.pico.spatial.ui.design.PicoTheme
import com.pico.spatial.ui.design.Text
import com.pico.spatial.ui.design.TextField
import com.pico.spatial.ui.design.TextFieldDefaults
import com.pico.spatial.ui.design.icons.PicoIcons
import com.pico.spatial.ui.design.icons.filled.Hand
import com.pico.spatial.ui.design.icons.outlined.ArrowLeft
import com.pico.spatial.ui.design.icons.outlined.ArrowRight
import com.pico.spatial.ui.design.icons.outlined.Camera3d
import com.pico.spatial.ui.design.icons.outlined.Delete
import com.pico.spatial.ui.design.icons.outlined.FolderPlus
import com.pico.spatial.ui.design.icons.outlined.Link
import com.pico.spatial.ui.design.icons.outlined.Message
import com.pico.spatial.ui.design.icons.outlined.ScanCodeEye
import com.pico.spatial.ui.design.icons.outlined.ZoomIn
import com.pico.spatial.ui.design.icons.outlined.ZoomOut
import com.pico.spatial.ui.design.windows.AlertDialog
import com.pico.spatial.ui.foundation.content.SpatialView
import com.pico.spatial.ui.foundation.layout.offset
import com.pico.spatial.ui.foundation.material.backgroundMaterial
import com.pico.spatial.ui.foundation.tooltip
import com.pico.spatial.ui.platform.Material
import com.pico.spatial.ui.platform.LocalSpatialContainerStateManager
import com.pico.spatial.ui.platform.containers.LocalSpatialNavigator
import com.pico.spatial.ui.platform.containers.SpatialNavigator
import com.pico.spatial.ui.platform.containers.StageStyle
import com.pico.spatial.ui.platform.ability.UpperLimbRenderMode
import com.pspl.spatiallive.avatarId
import com.pspl.spatiallive.avatarWindowDepth
import com.pspl.spatiallive.chatId
import com.pspl.spatiallive.connectionId
import com.pspl.spatiallive.debugId
import com.pspl.spatiallive.libraryId
import com.pspl.spatiallive.live2dId
import com.pspl.spatiallive.firstPersonHandsStageId
import com.pspl.spatiallive.platform.SpatialApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import kotlin.math.roundToInt

private val studioAccent = Color(0xFF82F1F5)
private val studioViolet = Color(0xFFC5A7FF)
private val studioText = Color(0xFFF0F6FF)
private val studioMuted = Color(0xFFACBFD9)
private val studioTile = Color(0xFF192D46)
private val studioEdge = Color(0xFF335477)
private const val studioItemStaggerMs = 55
private const val studioWindowExitMs = 180
private const val showDesktopMotionControls = false
internal const val showVrmHandControls = false

@Composable
internal fun StudioBar(state: StudioState) {
    val context = LocalContext.current
    val navigator = LocalSpatialNavigator.current
    val scope = rememberCoroutineScope()
    var showBarItems by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        withFrameNanos { }
        showBarItems = true
    }
    LaunchedEffect(state) {
        state.initialize(context)
    }
    LaunchedEffect(state, navigator) {
        if (!state.openedInitialWindows) {
            delay(600)
            state.openedInitialWindows = true
            navigator.showAvatar(state)
            navigator.openWindowContainer(chatId, "chat")
        }
    }
    val openAvatar = when {
        avatarId in state.openWindows -> avatarId to "avatar"
        live2dId in state.openWindows -> live2dId to "live2d"
        else -> null
    }
    val chatOpen = chatId in state.openWindows
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Row(
            Modifier.height(66.dp).clip(CircleShape)
                .backgroundMaterial(enable = true, style = Material.Regular)
                .padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(7.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            StudioBarItem(showBarItems, index = 0) {
                AvatarThumbnail(
                    state.preferLive2d, Modifier.size(38.dp), state.activeModel,
                    state.activeAvatar?.name.orEmpty(), state.activeModel in state.thumbnailReady,
                )
            }
            StudioBarItem(showBarItems, index = 1) {
                StudioIconButton(PicoIcons.Outlined.FolderPlus, "载入模型") {
                    navigator.openWindowContainer(libraryId, "library")
                }
            }
            StudioBarItem(showBarItems, index = 2) {
                StudioIconButton(
                    PicoIcons.Outlined.Camera3d, if (openAvatar == null) "打开动捕浏览" else "关闭动捕浏览",
                    active = openAvatar != null,
                ) {
                    if (openAvatar == null) navigator.showAvatar(state)
                    else scope.launch { navigator.dismissPanel(state, openAvatar.first, openAvatar.second) }
                }
            }
            StudioBarItem(showBarItems, index = 3) {
                StudioIconButton(
                    PicoIcons.Outlined.Message, if (chatOpen) "关闭弹幕姬" else "打开弹幕姬", active = chatOpen,
                ) {
                    if (chatOpen) scope.launch { navigator.dismissPanel(state, chatId, "chat") }
                    else navigator.openWindowContainer(chatId, "chat")
                }
            }
            StudioBarItem(showBarItems, index = 4) {
                StudioIconButton(PicoIcons.Outlined.Link, "连接") {
                    navigator.openWindowContainer(connectionId, "connection")
                }
            }
            AnimatedVisibility(showVrmHandControls && state.canTrackHands, enter = fadeIn(), exit = fadeOut()) {
                StudioBarItem(showBarItems, index = 5) {
                    StudioIconButton(PicoIcons.Filled.Hand, if (state.handsEnabled) "手捕开" else "手捕关", state.handsEnabled) {
                        state.handsEnabled = !state.handsEnabled
                        if (state.handsEnabled) navigator.openWindowContainer(debugId, "debug")
                    }
                }
            }
        }
    }
}

@Composable
private fun StudioBarItem(entered: Boolean, index: Int, content: @Composable () -> Unit) {
    val progress = animateFloatAsState(
        targetValue = if (entered) 1f else 0f,
        animationSpec = tween(340, delayMillis = index * studioItemStaggerMs, easing = FastOutSlowInEasing),
        label = "Studio bar item entrance",
    )
    Box(Modifier.graphicsLayer {
        val fraction = progress.value
        alpha = fraction
        translationY = 10.dp.toPx() * (1f - fraction)
        scaleX = 0.91f + 0.09f * fraction
        scaleY = scaleX
    }) { content() }
}

@Composable
internal fun StudioIconButton(
    icon: ImageVector,
    label: String,
    active: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    IconButton(
        onClick = onClick,
        enabled = enabled,
        size = IconButtonDefaults.iconButtonSize(46.dp),
        modifier = Modifier.offset(z = 3.dp).tooltip(text = label),
        colors = if (active) IconButtonDefaults.iconButtonColors(
            containerColor = Color(0xCC405BC8),
            contentColor = Color.White,
        ) else IconButtonDefaults.iconButtonColors(),
    ) { Icon(icon, contentDescription = label, modifier = Modifier.size(25.dp)) }
}

internal fun SpatialNavigator.showAvatar(state: StudioState) {
    if (state.preferLive2d) {
        openWindowContainer(live2dId, "live2d")
    } else openWindowContainer(avatarId, "avatar")
}

@Composable
internal fun AnimatedStudioWindow(state: StudioState, id: String, content: @Composable () -> Unit) {
    val onstage by LocalSpatialContainerStateManager.current.isOnstage
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    val visibleWindow = onstage && lifecycle.isAtLeast(Lifecycle.State.STARTED)
    DisposableEffect(state, id, visibleWindow) {
        if (visibleWindow) state.openWindows += id else state.openWindows -= id
        onDispose { state.openWindows -= id }
    }
    var entered by remember { mutableStateOf(false) }
    LaunchedEffect(id) {
        withFrameNanos { }
        entered = true
    }
    val enter = if (id == chatId) {
        fadeIn(tween(360)) + scaleIn(tween(360), initialScale = 0.94f) +
            slideInVertically(tween(360)) { it / 16 }
    } else {
        fadeIn(tween(210)) + scaleIn(tween(210), initialScale = 0.96f)
    }
    AnimatedVisibility(
        visible = entered && id !in state.closingWindows,
        enter = enter,
        exit = fadeOut(tween(studioWindowExitMs)) + scaleOut(tween(studioWindowExitMs), targetScale = 0.96f),
    ) { content() }
}

private suspend fun SpatialNavigator.dismissPanel(state: StudioState, id: String, tag: String) {
    if (id in state.closingWindows) return
    state.closingWindows += id
    try {
        withContext(NonCancellable) {
            delay(studioWindowExitMs + 5L)
            closeWindowContainer(id, tag)
        }
    } finally { state.closingWindows -= id }
}

@Composable
internal fun AvatarLibraryWindow(state: StudioState) {
    val context = LocalContext.current
    val navigator = LocalSpatialNavigator.current
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf("") }
    var pendingDelete by remember { mutableStateOf<SavedAvatar?>(null) }
    fun choose(live2d: Boolean, entry: SavedAvatar? = null) {
        scope.launch {
            if (state.preferLive2d != live2d) {
                if (state.preferLive2d) navigator.dismissPanel(state, live2dId, "live2d")
                else navigator.dismissPanel(state, avatarId, "avatar")
            }
            if (entry != null) {
                state.selectAvatar(context, entry)
            } else {
                state.selectBuiltInAvatar(context, live2d)
            }
            navigator.showAvatar(state)
            navigator.dismissPanel(state, libraryId, "library")
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            status = "正在读取模型…"
            runCatching { copyAvatar(context, uri) }
                .onSuccess { choose(it.live2d, it) }
                .onFailure {
                    if (it is kotlinx.coroutines.CancellationException) throw it
                    status = it.message ?: "读取失败"
                }
        }
    }
    StudioPanel("模型库") {
        Text("添加模型", style = PicoTheme.typography.titleMedium)
        Text("可以选择vrm1.0或是Live2d模型", style = PicoTheme.typography.bodyMediumMultiline)
        Button(onClick = { picker.launch(arrayOf("*/*")) }, modifier = Modifier.fillMaxWidth()) {
            Text("从 PICO 文件载入")
        }
        LanModelUploadControls(state)
        if (status.isNotBlank()) Text(status)
        Text("最近使用", style = PicoTheme.typography.titleMedium)
        if (state.avatars.isEmpty()) Text("从本机或局域网添加的角色会出现在这里。")
        for (entry in state.avatars) key(entry.file) {
            val format = if (entry.live2d) "Live2D" else if (entry.vrm) "VRM" else "GLB"
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ModelLibraryItem(
                    entry.name, format, entry.live2d, entry.file,
                    selected = entry.file == state.activeModel,
                    thumbnailReady = entry.file in state.thumbnailReady,
                    modifier = Modifier.weight(1f),
                ) { choose(entry.live2d, entry) }
                StudioIconButton(PicoIcons.Outlined.Delete, "删除 ${entry.name}") { pendingDelete = entry }
            }
        }
        if (state.hasLive2d || state.hasVrmSample) {
            Text("内置示例", style = PicoTheme.typography.titleMedium)
            state.builtInVrm?.let { sample ->
                ModelLibraryItem(sample.label, "VRM 1.0", false,
                    selected = !state.preferLive2d && state.selectedModel == null) { choose(false) }
            }
            if (state.hasLive2d) ModelLibraryItem("大肥鱼", "Live2D", true,
                selected = state.preferLive2d && state.live2dFile == null) { choose(true) }
        }
    }
    pendingDelete?.let { entry ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("删除自定义模型") },
            content = {
                Text("删除「${entry.name}」？", style = PicoTheme.typography.bodyMediumMultiline)
            },
            buttons = {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = { pendingDelete = null },
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = PicoTheme.colorScheme.fillSecondary,
                            contentColor = PicoTheme.colorScheme.labelPrimary,
                        ),
                    ) { Text("取消") }
                    Button(
                        onClick = {
                            pendingDelete = null
                            status = runCatching { state.removeAvatar(context, entry.file.name) }
                                .fold(
                                    onSuccess = { "已删除「${entry.name}」。" },
                                    onFailure = { it.message ?: "无法删除模型。" },
                                )
                        },
                        modifier = Modifier.weight(1f),
                    ) { Text("确认删除") }
                }
            },
        )
    }
}

@Composable
private fun ModelLibraryItem(
    name: String,
    format: String,
    live2d: Boolean,
    file: File? = null,
    selected: Boolean,
    thumbnailReady: Boolean = false,
    modifier: Modifier = Modifier.fillMaxWidth(),
    onClick: () -> Unit,
) {
    Button(
        onClick = onClick,
        modifier = modifier.semantics { contentDescription = "$name · $format" },
        colors = if (selected) ButtonDefaults.buttonColors(containerColor = studioTile, contentColor = studioText)
            else ButtonDefaults.buttonColors(),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(vertical = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AvatarThumbnail(live2d, Modifier.size(42.dp), file, name, thumbnailReady)
            Column(Modifier.weight(1f)) {
                Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(format, style = PicoTheme.typography.labelSmall)
            }
            if (selected) Text("使用中", style = PicoTheme.typography.labelSmall, color = studioAccent)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ConnectionsWindow(state: StudioState) {
    val context = LocalContext.current
    val navigator = LocalSpatialNavigator.current
    val scope = rememberCoroutineScope()
    val bridge = remember(context) { DesktopBridge(context) }
    val requestFacePermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) state.setNativeFaceCapture(true, context)
        else state.onNativeFacePermissionDenied()
    }
    fun output(protocol: String, active: Boolean) {
        scope.launch {
            val body = JSONObject().put("port", if (protocol == "vts") 8001 else 39539).put("version", state.vmcVersion)
            val action = if (active) "stop" else "start"
            runCatching { bridge.request("output/$protocol/$action", body) }.onSuccess(state::updateOutputs)
                .onFailure { state.bridgeMessage = it.message ?: "电脑桥接不可达" }
        }
    }
    StudioPanel("连接") {
        Text("绿幕网页", style = PicoTheme.typography.titleMedium)
        GreenWebControls(state)
        if (showDesktopMotionControls) {
            Text("桌面动捕", style = PicoTheme.typography.titleMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { output("vts", state.vtsActive) }, size = ButtonDefaults.Small) {
                    Text(if (state.vtsActive) "停止 VTube Studio" else "发送到 VTube Studio")
                }
                Button(onClick = { output("vmc", state.vmc) }, size = ButtonDefaults.Small) {
                    Text(if (state.vmc) "停止 Warudo" else "发送到 Warudo")
                }
            }
            Button(
                enabled = !state.vmc,
                size = ButtonDefaults.Small,
                onClick = { state.vmcVersion = if (state.vmcVersion == "0.x") "1.0" else "0.x" },
            ) { Text("VMC · VRM " + state.vmcVersion) }
            if (state.bridgeMessage.isNotBlank()) Text(state.bridgeMessage)
        }
        Text("头显追踪", style = PicoTheme.typography.titleMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                size = ButtonDefaults.Small,
                onClick = {
                    when {
                        state.nativeFaceEnabled -> state.setNativeFaceCapture(false)
                        context.checkSelfPermission(nativeFacePermission) == PackageManager.PERMISSION_GRANTED ->
                            state.setNativeFaceCapture(true, context)
                        else -> requestFacePermission.launch(nativeFacePermission)
                    }
                },
            ) {
                Text(if (state.nativeFaceEnabled) "关闭系统面捕" else "开启系统面捕")
            }
            Button(onClick = { state.setNativeHeadTracking(!state.nativeHeadEnabled) }, size = ButtonDefaults.Small) {
                Text(if (state.nativeHeadEnabled) "关闭系统头追" else "系统头追")
            }
        }
        if (state.nativeFaceStatus.isNotBlank()) Text(state.nativeFaceStatus)
        if (state.nativeHeadStatus.isNotBlank()) Text(state.nativeHeadStatus)
        Button(
            onClick = { scope.launch { navigator.dismissPanel(state, connectionId, "connection") } },
            size = ButtonDefaults.Small,
        ) { Text("收起") }
    }
}

@Composable
internal fun DebugWindow(state: StudioState) {
    StudioPanel("动捕调试") {
        ExpressionSignal(state)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Button(enabled = !state.faceCaptureEnabled, size = ButtonDefaults.Small, onClick = { state.playing = !state.playing }) { Text(if (state.playing) "暂停预演" else "播放预演") }
            Button(enabled = !state.faceCaptureEnabled, size = ButtonDefaults.Small, onClick = { state.playing = false; state.show(28 to 1f, 38 to 1f) }) { Text("眨眼") }
            Button(enabled = !state.faceCaptureEnabled, size = ButtonDefaults.Small, onClick = { state.playing = false; state.show(7 to 1f) }) { Text("张嘴") }
            Button(enabled = !state.faceCaptureEnabled, size = ButtonDefaults.Small, onClick = { state.playing = false; state.show() }) { Text("归零") }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Button(size = ButtonDefaults.Small, onClick = {
                state.previewHead = HeadMotion(Vector3.ZERO, Quat(0f, 0.25f, 0f, 0.968f))
            }) { Text("左转") }
            Button(size = ButtonDefaults.Small, onClick = {
                state.previewHead = HeadMotion(Vector3.ZERO, Quat(0f, -0.25f, 0f, 0.968f))
            }) { Text("右转") }
            Button(size = ButtonDefaults.Small, onClick = {
                state.previewHead = HeadMotion(Vector3.ZERO, Quat(0f, 0f, 0.16f, 0.987f))
            }) { Text("歪头") }
            Button(size = ButtonDefaults.Small, onClick = { state.previewHead = null }) { Text("回正") }
        }
        if (showVrmHandControls) FirstPersonHandsButton(state)
    }
}

@Composable
private fun FirstPersonHandsButton(state: StudioState, modifier: Modifier = Modifier) {
    val navigator = LocalSpatialNavigator.current
    val scope = rememberCoroutineScope()
    Button(
        modifier = modifier,
        enabled = state.canTrackHands,
        onClick = {
            scope.launch {
                navigator.openStage(
                    firstPersonHandsStageId, StageStyle.Mixed, upperLimbRenderMode = UpperLimbRenderMode.Hidden,
                )
            }
        },
    ) { Text("第一人称 VRM 手") }
}

@Composable
internal fun StudioPanel(title: String, content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
    var entered by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { entered = true }
    AnimatedVisibility(visible = entered, enter = fadeIn(), exit = fadeOut()) {
        Column(
            Modifier.fillMaxSize().padding(start = 20.dp, top = 20.dp, end = 20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(title, style = PicoTheme.typography.headlineSmall)
            Column(
                Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 20.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                content = content,
            )
        }
    }
}
@Composable
private fun HudButton(label: String, modifier: Modifier = Modifier, accent: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) {
    Button(
        onClick = onClick, modifier = modifier, enabled = enabled, size = ButtonDefaults.Small,
        colors = ButtonDefaults.buttonColors(
            containerColor = if (accent) studioAccent else studioTile,
            contentColor = if (accent) Color(0xFF06242E) else studioText,
        ),
    ) { Text(label) }
}

@Composable
private fun ExpressionSignal(state: StudioState) {
    val shape = RoundedCornerShape(12.dp)
    val frame = state.frame
    Row(
        Modifier.fillMaxWidth().height(130.dp).background(Color(0xFF0A162A), shape).border(1.dp, studioEdge, shape).padding(10.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text("表情信号", color = studioMuted, fontSize = 13.sp)
            Canvas(Modifier.fillMaxWidth().height(80.dp)) {
                val samples = state.history
                for (grid in 0..12) {
                    val x = grid * size.width / 12
                    drawLine(studioEdge.copy(alpha = 0.48f), Offset(x, 0f), Offset(x, size.height))
                }
                for (grid in 0..4) {
                    val y = grid * size.height / 4
                    drawLine(studioEdge.copy(alpha = 0.48f), Offset(0f, y), Offset(size.width, y))
                }
                for ((color, channel) in listOf(studioViolet to SignalSample::blink, studioAccent to SignalSample::jaw)) {
                    val path = Path()
                    samples.forEachIndexed { index, sample ->
                        val x = size.width * index / samples.lastIndex
                        val y = size.height * (0.91f - 0.8f * channel(sample))
                        if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
                    }
                    drawPath(path, color.copy(alpha = 0.17f), style = Stroke(width = 6.dp.toPx(), cap = StrokeCap.Round))
                    drawPath(path, color, style = Stroke(width = 1.5.dp.toPx(), cap = StrokeCap.Round))
                }
            }
        }
        Column(Modifier.width(118.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
            MeterLine("左眼闭合", frame["eyeBlinkLeft"] ?: 0f, studioViolet)
            MeterLine("右眼闭合", frame["eyeBlinkRight"] ?: 0f, studioViolet)
            MeterLine("下颌张开", frame["jawOpen"] ?: 0f, studioAccent)
        }
    }
}

@Composable
private fun MeterLine(label: String, level: Float, tint: Color) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = studioMuted, fontSize = 13.sp)
        Text("${(level * 100).roundToInt()}%", color = tint, fontSize = 16.sp, fontFamily = FontFamily.Monospace)
    }
}

@Composable
internal fun AvatarTrackingControls(
    state: StudioState,
    modifier: Modifier = Modifier,
    extraControls: @Composable RowScope.() -> Unit = {},
) {
    Row(
        modifier.padding(9.dp).clip(CircleShape)
            .backgroundMaterial(enable = true, style = Material.Regular).padding(5.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StudioIconButton(
            if (state.faceView) PicoIcons.Outlined.ZoomOut else PicoIcons.Outlined.ZoomIn,
            if (state.faceView) "切换到全身" else "切换到胸像",
        ) { state.faceView = !state.faceView }
        StudioIconButton(
            PicoIcons.Outlined.ScanCodeEye,
            "重新校准面捕朝向",
            enabled = state.nativeHeadEnabled,
            onClick = state::recenterHeadTracking,
        )
        extraControls()
    }
}

@Composable
internal fun VrmAvatarWindow(state: StudioState) {
    var entered by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { entered = true }
    val visible by animateFloatAsState(if (entered && avatarId !in state.closingWindows) 1f else 0f, tween(180), label = "角色窗口透明度")
    Box(Modifier.fillMaxSize()) {
        AvatarWindow(state, bust = state.faceView, opacity = visible)
        if (state.selectedModel != null || state.hasVrmSample) {
            AvatarTrackingControls(
                state,
                Modifier.align(Alignment.BottomCenter).offset(z = avatarWindowDepth - 40.dp),
            ) {
                StudioIconButton(PicoIcons.Outlined.ArrowLeft, "向左旋转") { state.rotateModel(-30f) }
                Text("⋮⋮", modifier = Modifier.pointerInput(state) {
                    detectHorizontalDragGestures(
                        onDragStart = { state.draggingModel = true },
                        onDragEnd = { state.draggingModel = false },
                        onDragCancel = { state.draggingModel = false },
                    ) { change, amount ->
                        change.consume()
                        state.rotateModel(amount / density * 0.75f)
                    }
                }.semantics { contentDescription = "拖动左右旋转模型" }.padding(10.dp))
                StudioIconButton(PicoIcons.Outlined.ArrowRight, "向右旋转") { state.rotateModel(30f) }
            }
        }
    }
}

@Composable
internal fun AvatarWindow(
    state: StudioState,
    modifier: Modifier = Modifier.fillMaxSize(),
    bust: Boolean = false,
    opacity: Float = 1f,
) {
    val context = LocalContext.current
    val model = state.selectedModel
    val sample = state.builtInVrm.takeIf { model == null }
    val isSample = sample != null
    val frame = state.frame
    val yaw by animateFloatAsState(state.modelYaw, if (state.draggingModel) snap() else tween(180), label = "角色转向")
    val framing by animateFloatAsState(if (bust) 1f else 0f, tween(360), label = "全身与胸像")
    key(model) {
        var error by remember { mutableStateOf<String?>(null) }
        val bindings = remember { mutableListOf<Pair<BlendShapeControllerComponent, List<VrmMorphDriver>>>() }
        val loggedBlink = remember { java.util.concurrent.atomic.AtomicBoolean() }
        var rig by remember { mutableStateOf<AvatarRig?>(null) }
        var poseFrames by remember { mutableStateOf<Cancellable?>(null) }
        LaunchedEffect(rig, poseFrames) {
            val activeRig = rig ?: return@LaunchedEffect
            if (poseFrames != null) return@LaunchedEffect
            while (isActive) {
                withFrameNanos {
                    activeRig.update(
                        state.headMotion, state.liveHands, state.liveBody,
                        state.nativeHeadPose, state.nativeHands, state.handCalibration,
                    )
                }
            }
        }
        DisposableEffect(Unit) { onDispose { poseFrames?.cancel() } }
        var placement by remember { mutableStateOf<AvatarPlacement?>(null) }
        BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
            val viewportPx = with(LocalDensity.current) { Vector3(maxWidth.toPx(), maxHeight.toPx(), 0f) }
            rig?.let { VrmSecondaryPoseRuntime(it) { yaw } }
            if (error == null) {
                SpatialView(
                    modifier = Modifier.fillMaxSize(),
                    initial = { content, _ ->
                        runCatching {
                            val (entity, layout) = withContext(Dispatchers.IO) {
                                if (model != null) {
                                    val layout = model.inputStream().buffered().use { runCatching { it.readVrmLayout() }.getOrNull() }
                                    val native = if (layout != null) prepareNativeVrm(context, model) else model
                                    val descriptor = ParcelFileDescriptor.open(native, ParcelFileDescriptor.MODE_READ_ONLY)
                                    val entity = AssetFileDescriptor(descriptor, 0, native.length()).use {
                                        Entity.loadSuspend(it, ModelFormat.GLTF)
                                    }
                                    entity to layout
                                } else {
                                    context.assets.open(sample?.asset ?: "pspl-host.glb").buffered().use { input ->
                                        val layout = runCatching { input.readVrmLayout() }.getOrNull()
                                        Entity.load(input, ModelFormat.GLTF) to layout
                                    }
                                }
                            }
                            if (isSample || model != null) {
                                val anchor = Entity()
                                val turntable = Entity()
                                anchor.addChild(turntable)
                                turntable.addChild(entity)
                                content.addEntity(anchor)
                                placement = AvatarPlacement.create(entity, anchor, turntable, layout)
                                if (layout != null) {
                                    rig = AvatarRig(entity, layout)
                                    poseFrames = anchor.scene?.subscribe(AnimationEvents.PostSystemUpdate::class.java) {
                                        rig?.update(
                                            state.headMotion, state.liveHands, state.liveBody,
                                            state.nativeHeadPose, state.nativeHands, state.handCalibration,
                                        )
                                    }
                                }
                            } else content.addEntity(entity)
                            bindShapes(entity, layout?.morphBindings.orEmpty(), bindings)
                            val boundEyelids = bindings.sumOf { (_, drivers) ->
                                drivers.count { it.isDeclaredEyelid }
                            }
                            android.util.Log.i("PSPLVrmExpressions", "eyelidTargets=$boundEyelids")
                            state.modelStatus = when {
                                sample != null -> "VRM 1.0 · ${sample.label}"
                                model == null -> "内置 3D 示例"
                                else -> "已载入 ${bindings.size} 个可驱动网格"
                            }
                        }.onFailure {
                            if (it is kotlinx.coroutines.CancellationException) throw it
                            error = if (it is OutOfMemoryError) "模型超过设备可用内存。请缩小贴图或减少网格后再打开。"
                            else it.message ?: "模型加载失败"
                        }
                    },
                    update = { content, _ ->
                        placement?.update(
                            content.convertSize(viewportPx, ViewCoordinateSpace.Local, content.localSpatialCoordinateSpace),
                            framing, yaw, opacity,
                        )
                        for ((controller, drivers) in bindings) {
                            val weights = drivers.map { it.weight(frame) }
                            val applied = controller.setBlendShapeWeights(weights)
                            if (applied && !loggedBlink.get() &&
                                drivers.indices.any { drivers[it].isDeclaredEyelid && weights[it] > 0.25f } &&
                                loggedBlink.compareAndSet(false, true)
                            ) {
                                android.util.Log.i("PSPLVrmExpressions", "trackedEyelidApplied=${state.nativeFaceEnabled}")
                            }
                        }
                    },
                )
            } else Text(error.orEmpty(), style = PicoTheme.typography.bodyLarge)
        }
    }
}

private class AvatarPlacement(
    private val anchor: TransformComponent,
    private val turntable: TransformComponent,
    private val opacity: OpacityControllerComponent?,
    private val size: Vector3,
    private val center: Vector3,
    private val chestY: Float,
    private val headZ: Float,
) {
    fun update(viewport: Vector3, bust: Float, yaw: Float, visibility: Float) {
        if (viewport.x <= 0f || viewport.y <= 0f) return
        val fullScale = minOf(viewport.x * 0.94f / size.x, viewport.y * 0.90f / size.y, 0.30f / size.z)
        val upperHeight = center.y + size.y / 2 - chestY
        val bustScale = (viewport.y * 0.93f / upperHeight).coerceIn(fullScale, 3.2f * fullScale)
        val scale = mix(fullScale, bustScale, bust)
        anchor.scaleVector = Vector3(scale, scale, scale)
        // The bottom of the volume clips below the chest while the model itself stays three-dimensional.
        anchor.position = Vector3(0f, mix(0f, -viewport.y / 2 + upperHeight * bustScale / 2, bust), 0f)
        anchor.quaternion = EulerAngles(yaw = yaw).toQuat()
        turntable.position = Vector3(-center.x, -mix(center.y, chestY + upperHeight / 2, bust), -mix(center.z, headZ, bust))
        opacity?.opacity = visibility * (1f - 0.14f * 4f * bust * (1f - bust))
    }

    companion object {
        fun create(entity: Entity, anchor: Entity, turntable: Entity, layout: VrmLayout?): AvatarPlacement? {
            val bounds = entity.getVisualBounds(relativeTo = anchor)
            if (bounds.isEmpty() || !bounds.size.y.isFinite() || bounds.size.y <= 0f) return null
            val size = bounds.size
            val center = bounds.center
            val bottom = center.y - size.y / 2
            val top = center.y + size.y / 2
            fun joint(name: String): Vector3? = layout?.bones?.get(name)?.let { bone ->
                entity.findEntity(bone)?.convertTransformTo(Transform(), anchor)?.position
            }
            val chest = joint("chest") ?: joint("upperChest")
            val chestY = chest?.y?.takeIf { it in (bottom + size.y * 0.45f)..(top - size.y * 0.20f) }
                ?: (bottom + size.y * 0.65f)
            val headZ = joint("head")?.z ?: center.z
            for (node in listOf(anchor, turntable)) node.components.set(TransformComponent())
            anchor.components.set(OpacityControllerComponent())
            return AvatarPlacement(
                anchor.components[TransformComponent::class.java] ?: return null,
                turntable.components[TransformComponent::class.java] ?: return null,
                anchor.components[OpacityControllerComponent::class.java],
                size, center, chestY, headZ,
            )
        }
    }
}

private fun mix(start: Float, end: Float, fraction: Float): Float = start + (end - start) * fraction

private fun bindShapes(
    entity: Entity,
    expressions: List<VrmMorphBinding>,
    bindings: MutableList<Pair<BlendShapeControllerComponent, List<VrmMorphDriver>>>,
) {
    val names = entity.components[ModelComponent::class.java]?.mesh?.getBlendShapeNames().orEmpty()
    if (names.isNotEmpty()) {
        entity.components.set(BlendShapeControllerComponent())
        entity.components[BlendShapeControllerComponent::class.java]?.let {
            bindings.add(it to vrmMorphWeights(entity.getName(), names.toList(), expressions))
        }
    }
    entity.getChildren().forEach { bindShapes(it, expressions, bindings) }
}

@Composable
internal fun ChatWindow(state: StudioState) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val service = remember(context) { (context.applicationContext as SpatialApplication).bilibiliChat }
    var code by remember { mutableStateOf("") }
    var hasSavedIdentity by remember(service) { mutableStateOf(service.savedChatIdentity().isNotEmpty()) }
    var chat by remember { mutableStateOf(JSONObject()) }
    var feedback by remember { mutableStateOf("演示弹幕") }
    var busy by remember { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }
    LaunchedEffect(service) {
        while (true) {
            hasSavedIdentity = service.savedChatIdentity().isNotEmpty()
            chat = service.status()
            delay(950)
        }
    }
    val status = chat.optString("status")
    val active = status in listOf("live", "connecting", "stopping")
    val configured = chat.optBoolean("configured")
    fun connect() {
        val identity = code.trim().ifEmpty { service.savedChatIdentity() }
        if (!active && identity.isBlank()) return
        busy = true
        scope.launch {
            runCatching { if (active) service.stop() else service.start(identity) }.onSuccess { next ->
                chat = next
                hasSavedIdentity = service.savedChatIdentity().isNotEmpty()
                showSettings = false
                code = ""
                feedback = if (active) "已断开" else ""
            }.onFailure { error ->
                if (error is kotlinx.coroutines.CancellationException) throw error
                feedback = error.message ?: "头显无法连接哔哩哔哩。"
            }
            busy = false
        }
    }
    val statusLine = when (status) {
        "live" -> "直播间 ${chat.optString("room")}"
        "connecting" -> "正在连接 B 站直播间…"
        "stopping" -> "正在断开直播间…"
        else -> if (!configured && showSettings) "当前 PSPL 版本缺少 B 站项目配置。" else chat.optString("info").ifBlank { feedback }
    }
    Column(Modifier.fillMaxSize().padding(10.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            Modifier.fillMaxWidth().background(Color(0xF3292146), RoundedCornerShape(18.dp)).padding(horizontal = 12.dp, vertical = 7.dp),
            horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("B 站弹幕", color = Color(0xFFFFE9FE), fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
                Text(statusLine, color = Color(0xFFDFCAFF), fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Button(
                onClick = { showSettings = !showSettings }, size = ButtonDefaults.Small,
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFF2D6FB), contentColor = Color(0xFF3C2754)),
            ) { Text(if (showSettings) "收起" else if (active) "已连接" else "连接") }
        }
        if (showSettings) {
            Column(
                Modifier.fillMaxWidth().background(Color(0xF3292146), RoundedCornerShape(16.dp)).padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                if (!active) {
                    Text("也可以在电脑浏览器打开 PSPL 网页，在「B 站弹幕」中输入身份码。", color = studioText)
                    state.greenWeb.link?.let { PcWebLink(it) }
                    TextField(
                        value = code, onValueChange = { code = it.take(128) }, singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        placeholder = {
                            Text(if (hasSavedIdentity) "已保存身份码" else "主播身份码", color = Color(0xFFD9C2F5))
                        },
                        visualTransformation = PasswordVisualTransformation(),
                        colors = TextFieldDefaults.textFieldColors(textColor = studioText, backgroundColor = Color(0xFF3C2C57)),
                    )
                }
                HudButton(
                    if (active) "断开连接" else "连接直播间",
                    enabled = !busy && status != "stopping" && (active || (configured && (code.isNotBlank() || hasSavedIdentity))),
                    onClick = ::connect,
                )
            }
        }
        val messages = chat.optJSONArray("messages")
        if (status == "live" && messages != null) {
            if (messages.length() == 0) ChatMessage("弹幕助手", "等待新弹幕…", 1)
            for (index in (messages.length() - 1) downTo maxOf(0, messages.length() - 18)) {
                val message = messages.getJSONObject(index)
                ChatMessage(message.optString("name"), message.optString("text"), index)
            }
        } else {
            ChatMessage("极光泡泡", "悬浮角色在左边！", 0)
            ChatMessage("布丁汽水", "眨眼测试通过～", 1)
            ChatMessage("像素猫猫", "准备好了，开播吧！", 2)
            ChatMessage("星糖列车", "今天玩什么游戏呀？", 0)
        }
    }
}

private data class ChatPalette(val start: Color, val end: Color, val ink: Color, val mascot: Color)

private val chatPalettes = listOf(
    ChatPalette(Color(0xFFF8E6FC), Color(0xFFDAD7FF), Color(0xFF42296A), Color(0xFFCB92DE)),
    ChatPalette(Color(0xFFFFF2DB), Color(0xFFFFD7DF), Color(0xFF724334), Color(0xFFF39EAE)),
    ChatPalette(Color(0xFFE5FCFF), Color(0xFFC8E1FA), Color(0xFF25496C), Color(0xFF87C6E8)),
)

@Composable
private fun ChatMessage(sender: String, message: String, tone: Int) {
    val palette = chatPalettes[tone % chatPalettes.size]
    val shape = RoundedCornerShape(17.dp)
    Box(
        Modifier.fillMaxWidth().clip(shape).background(Brush.horizontalGradient(listOf(palette.start, palette.end)))
            .border(1.dp, Color.White, shape),
    ) {
        Canvas(Modifier.matchParentSize()) {
            val end = Offset(size.width - 19.dp.toPx(), size.height / 2f)
            val radius = 7.dp.toPx()
            drawLine(Color.White.copy(alpha = 0.8f), end.copy(x = end.x - radius), end.copy(x = end.x + radius), 1.4.dp.toPx())
            drawLine(Color.White.copy(alpha = 0.8f), end.copy(y = end.y - radius), end.copy(y = end.y + radius), 1.4.dp.toPx())
            drawCircle(Color.White.copy(alpha = 0.7f), 2.dp.toPx(), end.copy(x = end.x - 12.dp.toPx(), y = end.y - 9.dp.toPx()))
        }
        Row(
            Modifier.fillMaxWidth().padding(start = 9.dp, end = 34.dp, top = 6.dp, bottom = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            ChatEmblem(palette)
            Column(Modifier.weight(1f)) {
                Text(sender, color = palette.ink.copy(alpha = 0.83f), fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(message, color = palette.ink, fontSize = 16.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun ChatEmblem(palette: ChatPalette) {
    Canvas(Modifier.size(36.dp).background(palette.mascot, CircleShape).border(2.dp, Color.White, CircleShape)) {
        val unit = size.width / 36f
        fun point(x: Float, y: Float) = Offset(x * unit, y * unit)
        val cream = Color(0xFFFFF8FC)
        drawCircle(cream, 4.6f * unit, point(11f, 12f))
        drawCircle(cream, 4.6f * unit, point(25f, 12f))
        drawCircle(cream, 11f * unit, point(18f, 19.5f))
        drawCircle(palette.ink, 1.6f * unit, point(14.3f, 19f))
        drawCircle(palette.ink, 1.6f * unit, point(21.7f, 19f))
        drawCircle(Color(0xFFF2A3C4), 1.9f * unit, point(11.4f, 22.5f))
        drawCircle(Color(0xFFF2A3C4), 1.9f * unit, point(24.6f, 22.5f))
        drawLine(palette.ink, point(16.6f, 23f), point(19.4f, 23f), 1.2f * unit, StrokeCap.Round)
    }
}
