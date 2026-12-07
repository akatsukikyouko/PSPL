package com.pspl.spatiallive.content

import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.pico.spatial.core.math.Quat
import com.pico.spatial.core.math.Vector3
import com.pico.spatial.tracking.body.BodyTrackingProvider
import com.pico.spatial.tracking.body.BodyTrackingStartInfo
import com.pico.spatial.tracking.eye.EyeTrackingProvider
import com.pico.spatial.tracking.hand.HandPose
import com.pico.spatial.tracking.hand.HandTrackingProvider
import com.pico.spatial.tracking.hmd.HMDPose
import com.pico.spatial.tracking.hmd.HMDTrackingProvider
import com.pico.spatial.ui.design.Button
import com.pico.spatial.ui.design.Text
import com.pico.spatial.ui.platform.containers.LocalSpatialNavigator
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

private const val handPermission = "com.picovr.permission.HAND_TRACKING"
private const val eyePermission = "com.picovr.permission.EYE_TRACKING"

internal data class HeadMotion(val position: Vector3, val rotation: Quat)
internal data class TrackedHands(val left: HandPose?, val right: HandPose?, val head: HMDPose?)

@Composable
internal fun MotionCaptureStage(state: StudioState, firstPersonHands: Boolean = false) {
    val context = LocalContext.current
    val navigator = LocalSpatialNavigator.current
    val scope = rememberCoroutineScope()
    val headset = remember { HMDTrackingProvider() }
    val hands = remember { HandTrackingProvider() }
    val eyes = remember { EyeTrackingProvider() }
    var origin by remember { mutableStateOf<HMDPose?>(null) }
    var headStatus by remember { mutableStateOf("等待头部 6DoF") }
    var handStatus by remember { mutableStateOf("手捕已关闭") }
    var modelStatus by remember { mutableStateOf("正在载入 VRM 双臂") }
    var granted by remember { mutableStateOf(context.checkSelfPermission(handPermission) == PackageManager.PERMISSION_GRANTED) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted = it }
    var eyeActive by remember { mutableStateOf(false) }
    var eyeStatus by remember { mutableStateOf("眼动已关闭") }
    var eyeGranted by remember { mutableStateOf(context.checkSelfPermission(eyePermission) == PackageManager.PERMISSION_GRANTED) }
    val requestEyePermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        eyeGranted = it
        if (!it) eyeStatus = "系统未授予眼动权限"
    }
    var bodyActive by remember { mutableStateOf(false) }
    var bodyStatus by remember { mutableStateOf("全身动捕已关闭") }
    var trackedHead by remember { mutableStateOf<HMDPose?>(null) }
    val handActive = showVrmHandControls && (firstPersonHands || (state.handsEnabled && state.canTrackHands))

    LaunchedEffect(firstPersonHands, state.canTrackHands) {
        if (showVrmHandControls && (firstPersonHands || state.canTrackHands)) {
            if (!firstPersonHands) state.handsEnabled = true
            if (!granted) permission.launch(handPermission)
        }
    }

    LaunchedEffect(headset) {
        try {
            val result = headset.start()
            headStatus = "头部追踪 · " + result.toString()
            headset.dataFlow.collect { sample ->
                val head = sample.hmdPose
                trackedHead = head
                val base = origin ?: head.also { origin = it }
                val inverse = base.rotation.conjugate()
                state.liveHead = HeadMotion(
                    inverse.rotateVector(head.position - base.position),
                    (inverse * head.rotation).normalize(),
                )
                headStatus = "头部 6DoF 已连接"
            }
        } finally {
            headset.stop()
            trackedHead = null
            state.liveHead = null
        }
    }
    LaunchedEffect(handActive, granted) {
        if (!handActive || !granted) {
            handStatus = if (handActive) "等待手追权限" else "手捕已关闭"
            return@LaunchedEffect
        }
        try {
            val result = hands.start()
            handStatus = "手追 · " + result.toString()
            hands.dataFlow.collect { sample ->
                state.liveHands = TrackedHands(sample.left, sample.right, trackedHead ?: headset.latestData?.hmdPose)
                val count = listOfNotNull(sample.left, sample.right).size
                handStatus = if (count == 0) "等待手部数据" else "${count} 只手已追踪"
            }
        } finally {
            hands.stop()
            state.liveHands = null
        }
    }
    LaunchedEffect(eyeActive, eyeGranted) {
        if (!eyeActive || !eyeGranted) return@LaunchedEffect
        try {
            eyeStatus = "眼动 · ${eyes.start()}"
            eyes.dataFlow.collect { sample ->
                state.liveEye = sample
                eyeStatus = "眼动已连接"
            }
        } finally {
            eyes.stop()
            state.liveEye = null
        }
    }
    LaunchedEffect(bodyActive) {
        if (!bodyActive) return@LaunchedEffect
        try {
            val settings = BodyTrackingStartInfo.Builder().apply { needCalibration = true }.build()
            bodyStatus = "全身追踪 · ${BodyTrackingProvider.start(settings)}"
            BodyTrackingProvider.dataFlow.collect { sample ->
                state.liveBody = sample
                val count = sample.bodyPose.bodyJoints.size
                bodyStatus = if (count > 0) "已收到 $count 个身体关节" else "等待体感追踪器数据"
            }
        } finally {
            BodyTrackingProvider.stop()
            state.liveBody = null
        }
    }
    val pose = state.liveHead
    val coordinates = pose?.position?.let {
        "位移 ${(it.x * 100).roundToInt()} / ${(it.y * 100).roundToInt()} / ${(it.z * 100).roundToInt()} cm"
    }
    Column(
        Modifier.padding(12.dp), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (firstPersonHands) {
            FirstPersonVrmHands(state) { modelStatus = it }
            Text(modelStatus)
        } else if (state.preferLive2d) Live2dWindow(state, Modifier.size(400.dp, 500.dp), showControls = false)
        else AvatarWindow(state, Modifier.size(480.dp, 500.dp))
        Text(listOfNotNull(headStatus, coordinates, handStatus.takeIf {
            showVrmHandControls && state.canTrackHands
        }).joinToString("  ·  "))
        if (state.faceCaptureEnabled) Text(state.faceCaptureStatus)
        val armStatus = if (state.liveBody?.bodyPose?.bodyJoints.isNullOrEmpty()) "手肘位置由头部和手腕估算" else bodyStatus
        Text(if (firstPersonHands) armStatus else "$eyeStatus  ·  $bodyStatus")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!firstPersonHands) Button(onClick = {
                    eyeActive = !eyeActive
                    if (eyeActive && !eyeGranted) requestEyePermission.launch(eyePermission)
                    if (!eyeActive) eyeStatus = "眼动已关闭"
            }) { Text(if (eyeActive) "关闭眼动" else "启用眼动") }
            Button(onClick = {
                bodyActive = !bodyActive
                if (!bodyActive) bodyStatus = "全身动捕已关闭"
            }) { Text(if (bodyActive) "关闭全身动捕" else "启用全身动捕") }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { origin = null }) { Text("重新校准") }
            if (showVrmHandControls && firstPersonHands && !granted) Button(onClick = { permission.launch(handPermission) }) {
                Text("授予手捕权限")
            } else if (showVrmHandControls && !firstPersonHands && state.canTrackHands) Button(onClick = {
                if (handActive && granted) state.handsEnabled = false
                else {
                    state.handsEnabled = true
                    if (!granted) permission.launch(handPermission)
                }
            }) { Text(if (handActive && granted) "关闭手捕" else "启用手捕") }
            Button(onClick = { scope.launch { navigator.closeStage() } }) { Text("返回共享空间") }
        }
    }
}
