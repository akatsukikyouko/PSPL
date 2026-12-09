package com.pspl.spatiallive.content

import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.pico.spatial.core.math.Quat
import com.pico.spatial.core.math.Vector3
import com.pico.spatial.tracking.body.BodyTrackingData
import com.pico.spatial.tracking.eye.EyeTrackingData
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sin

internal enum class BuiltInVrm(val asset: String, val label: String) {
    Local("local/spatial-avatar.vrm", "拉潘"),
    AvatarSampleA("models/AvatarSample_A.vrm", "AvatarSample_A · VRoid Project"),
}

/** One hand as reported by the headset: joint positions plus the wrist orientation. */
internal data class NativeHand(val joints: Map<String, Vector3>, val wristRotation: Quat)

// PICO's native joint order matches Spatial SDK's HandJoint.Index enum: PALM first, then WRIST.
private val handJointNames = listOf(
    "PALM", "WRIST",
    "THUMB_METACARPAL", "THUMB_PROXIMAL", "THUMB_DISTAL", "THUMB_TIP",
    "INDEX_METACARPAL", "INDEX_PROXIMAL", "INDEX_INTERMEDIATE", "INDEX_DISTAL", "INDEX_TIP",
    "MIDDLE_METACARPAL", "MIDDLE_PROXIMAL", "MIDDLE_INTERMEDIATE", "MIDDLE_DISTAL", "MIDDLE_TIP",
    "RING_METACARPAL", "RING_PROXIMAL", "RING_INTERMEDIATE", "RING_DISTAL", "RING_TIP",
    "LITTLE_METACARPAL", "LITTLE_PROXIMAL", "LITTLE_INTERMEDIATE", "LITTLE_DISTAL", "LITTLE_TIP",
)

// Eye blink shaping for the on-device tracker.
// Measured behaviour: resting eyelid sits near 0.10-0.20, and closing ONE eye leaks 0.30-0.67
// into the other channel, so a naive mapping blinks both eyes. A 0.30 dead zone removes the
// cross-talk floor, and the gamma keeps normal blinks readable after that cut.
private const val blinkIdle = 0.30f
private const val blinkSpan = 0.60f
private const val blinkMax = 0.62f
private const val blinkGamma = 0.85f
private const val jawOpenChannel = 7
private const val blinkLeftChannel = 28
private const val blinkRightChannel = 38
// Cross-eye leakage: one eye ahead by more than [blinkWinkGap] means a wink, and the weaker
// channel keeps only what exceeds [blinkLeak] of the closing value.
private const val blinkWinkGap = 0.15f
private const val blinkLeak = 0.75f
// Hand tracking only returns joints when the request carries mode 1.
private const val nativeHandMode = 1

// The VRM mouth reads shallow at 1:1 because `aa` subtracts part of mouthClose, so give the
// jaw channel extra travel. 1.5 matches what feels right when speaking.
private const val mouthGain = 1.5f

// One-pole low-pass applied to the raw tracker output. The native feed is 30 Hz and carries
// visible jitter on the eye-look channels; 0.4 keeps latency under two frames.
private const val faceSmoothing = 0.40f
private const val headSmoothing = 0.50f

internal class StudioState {
    var playing by mutableStateOf(true)
    var faceCaptureEnabled by mutableStateOf(false)
        private set
    var faceCaptureStatus by mutableStateOf("")
        private set
    var nativeFaceEnabled by mutableStateOf(false)
        private set
    var nativeFaceStatus by mutableStateOf("")
        private set
    var nativeHeadEnabled by mutableStateOf(false)
        private set
    var nativeHeadStatus by mutableStateOf("")
        private set
    var handCalibration by mutableStateOf(0)
        private set
    var nativeHands by mutableStateOf<Map<String, NativeHand>>(emptyMap())
        private set
    /** Absolute head pose from the tracker, used to place native wrist samples. */
    var nativeHeadPose by mutableStateOf<HeadMotion?>(null)
        private set
    var frame by mutableStateOf<Map<String, Float>>(emptyMap())
        private set
    val live2dFrame: Map<String, Float>
        get() {
            val blink = nativeLive2dBlink ?: return frame
            return frame + mapOf("eyeBlinkLeft" to blink.left, "eyeBlinkRight" to blink.right)
        }
    var history by mutableStateOf(List(64) { SignalSample(0f, 0f) })
        private set
    var selectedModel by mutableStateOf<File?>(null)
        private set
    var live2dFile by mutableStateOf<File?>(null)
        private set
    var hasLive2d by mutableStateOf(false)
    var builtInVrm by mutableStateOf<BuiltInVrm?>(null)
        private set
    val hasVrmSample get() = builtInVrm != null
    var preferLive2d by mutableStateOf(false)
        private set
    var faceView by mutableStateOf(false)
    var modelYaw by mutableStateOf(0f)
    var draggingModel by mutableStateOf(false)
    var openWindows by mutableStateOf(emptySet<String>())
    var closingWindows by mutableStateOf(emptySet<String>())
    fun rotateModel(byDegrees: Float) {
        modelYaw += byDegrees
    }
    var handsEnabled by mutableStateOf(false)
    var liveHead by mutableStateOf<HeadMotion?>(null)
    var previewHead by mutableStateOf<HeadMotion?>(null)
    val headMotion get() = liveHead ?: previewHead
    var liveHands by mutableStateOf<TrackedHands?>(null)
    var liveEye by mutableStateOf<EyeTrackingData?>(null)
    var liveBody by mutableStateOf<BodyTrackingData?>(null)
    var vts by mutableStateOf("idle")
    val vtsActive get() = vts != "idle" && vts != "error"
    var vmc by mutableStateOf(false)
    var vmcVersion by mutableStateOf("0.x")
    val greenWeb = GreenWebOutput()
    val modelUpload = ModelUploadHost()
    var bridgeMessage by mutableStateOf("等待电脑连接")
    var avatars by mutableStateOf(emptyList<SavedAvatar>())
        private set
    var thumbnailReady by mutableStateOf(emptySet<File>())
    val activeModel get() = if (preferLive2d) live2dFile else selectedModel
    val activeAvatar get() = avatars.firstOrNull { it.file == activeModel }
    val canTrackHands: Boolean get() = !preferLive2d &&
        (selectedModel?.let { file -> avatars.any { it.file == file && it.vrm } } ?: hasVrmSample)
    var modelStatus by mutableStateOf("内置 3D 示例")
    var openedInitialWindows = false
    private val motionScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var faceCaptureJob: Job? = null
    private var nativeFaceJob: Job? = null
    private var nativeHeadJob: Job? = null
    private var nativeHandsJob: Job? = null
    private val handJoints = FloatArray(26 * 7)
    private var headOriginPos: Vector3? = null
    private var headOriginRot: Quat? = null
    private val smoothedFace = FloatArray(52)
    private var facePrimed = false
    private var nativeLive2dBlink: Live2dBlink? = null
    private var smoothedHeadPos: Vector3? = null
    private var smoothedHeadRot: Quat? = null

    private val started = SystemClock.elapsedRealtime()
    private var channels = emptyList<String>()

    fun initialize(context: Context) {
        if (channels.isNotEmpty()) return
        val data = JSONArray(context.assets.open("pico-arkit.json").bufferedReader().use { it.readText() })
        channels = List(data.length()) { data.getString(it) }
        hasLive2d = live2dSampleAssets.any { asset ->
            runCatching { context.assets.open(asset).use { true } }.getOrDefault(false)
        }
        builtInVrm = BuiltInVrm.entries.firstOrNull { sample ->
            runCatching { context.assets.open(sample.asset).use { true } }.getOrDefault(false)
        }
        val imports = context.getSharedPreferences("avatar-import", Context.MODE_PRIVATE)
        val oldFile = imports.getString("file", null)
        val historyJson = runCatching { JSONArray(imports.getString("history", "[]")) }.getOrDefault(JSONArray())
        avatars = List(historyJson.length()) { index -> historyJson.getJSONObject(index) }
            .map { item -> SavedAvatar(File(context.filesDir, item.getString("file")), item.getString("name"), item.getBoolean("live2d"), item.optBoolean("vrm")) }
            .filter { it.file.isFile }
        if (avatars.isEmpty() && oldFile != null) {
            val legacy = File(context.filesDir, oldFile)
            if (legacy.isFile) avatars = listOf(SavedAvatar(legacy, "之前导入的角色", imports.getBoolean("live2d", false)))
        }
        val saved = avatars.firstOrNull { it.file.name == oldFile }
        val live2d = saved?.live2d ?: imports.getBoolean("live2d", hasLive2d && !hasVrmSample)
        val previewLive2d = !imports.contains("live2d") && saved == null &&
            File(context.filesDir, "live2d-auto").isFile
        val preferredLive2d = live2d || previewLive2d
        val hasBuiltIn = if (preferredLive2d) hasLive2d else hasVrmSample
        val restored = saved ?: if (oldFile != null && !hasBuiltIn) {
            avatars.firstOrNull { it.live2d == preferredLive2d }
        } else null
        applyAvatarSelection(preferredLive2d, restored)
        show()
        // Test hook: `run-as <pkg> touch files/native-face-auto` enables the on-device face
        // capture at launch without tapping the window, so automation can verify the pipeline.
        if (File(context.filesDir, "native-face-auto").isFile) setNativeFaceCapture(true, context)
        modelUpload.start(context) { uploaded -> addAvatar(context, uploaded) }
        greenWeb.start(context, this)
        if (File(context.filesDir, "tracking-probe").isFile) {
            TrackingProbe.start(motionScope)
            setNativeHeadTracking(true)
        }
        val bridge = DesktopBridge(context)
        motionScope.launch {
            while (isActive) {
                if (playing && !faceCaptureEnabled && !nativeFaceEnabled) animate()
                delay(45)
            }
        }
        motionScope.launch {
            var errors = 0
            while (isActive) {
                val sending = vts == "live" || vmc
                val active = vtsActive || vmc
                try {
                    val status = if (sending && frame.isNotEmpty()) {
                        bridge.request("output/frame", webMotionFrame(this@StudioState, faceView, includeHands = false))
                    } else if (active) bridge.request("output/status") else null
                    if (status != null) updateOutputs(status)
                    errors = 0
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    if (++errors >= 3) bridgeMessage = error.message ?: "电脑桥接不可达。"
                }
                delay(if (errors >= 3) 650 else if (sending) 45 else if (active) 350 else 250)
            }
        }
    }

    fun selectAvatar(context: Context, avatar: SavedAvatar) {
        applyAvatarSelection(avatar.live2d, avatar)
        avatars = listOf(avatar) + avatars.filterNot { it.file == avatar.file }
        avatarHistory(context).storeSelection(avatar.live2d, avatar).apply()
    }

    fun selectBuiltInAvatar(context: Context, live2d: Boolean) {
        applyAvatarSelection(live2d)
        avatarHistory(context).storeSelection(live2d, null).apply()
    }

    private fun applyAvatarSelection(live2d: Boolean, avatar: SavedAvatar? = null) {
        if (live2d) live2dFile = avatar?.file else selectedModel = avatar?.file
        preferLive2d = live2d
        modelStatus = avatar?.name ?: when {
            live2d && hasLive2d -> "Live2D · 大肥鱼"
            live2d -> "请选择一个 Live2D 模型"
            builtInVrm != null -> "VRM 1.0 · ${builtInVrm?.label}"
            else -> "内置 3D 示例"
        }
    }

    fun addAvatar(context: Context, avatar: SavedAvatar) {
        avatars = listOf(avatar) + avatars.filterNot { it.file == avatar.file }
        avatarHistory(context).apply()
    }

    fun removeAvatar(context: Context, id: String): Boolean {
        val avatar = avatars.firstOrNull { it.file.name == id } ?: return false
        check(!avatar.file.exists() || avatar.file.delete()) { "无法删除模型文件。" }
        val wasActive = activeModel == avatar.file
        avatars = avatars.filterNot { it.file == avatar.file }
        if (live2dFile == avatar.file) live2dFile = null
        if (selectedModel == avatar.file) selectedModel = null
        thumbnailReady -= avatar.file
        avatarThumbnailFile(context, avatar.file).delete()

        if (wasActive) {
            val hasBuiltIn = if (avatar.live2d) hasLive2d else hasVrmSample
            val replacement = if (hasBuiltIn) null else avatars.firstOrNull { it.live2d == avatar.live2d }
            if (replacement != null) selectAvatar(context, replacement)
            else selectBuiltInAvatar(context, avatar.live2d)
        } else avatarHistory(context).apply()
        return true
    }

    private fun SharedPreferences.Editor.storeSelection(live2d: Boolean, avatar: SavedAvatar?) =
        putBoolean("live2d", live2d).putString("file", avatar?.file?.name)

    private fun avatarHistory(context: Context): SharedPreferences.Editor {
        val history = JSONArray(avatars.map {
            JSONObject().put("file", it.file.name).put("name", it.name).put("live2d", it.live2d).put("vrm", it.vrm)
        })
        return context.getSharedPreferences("avatar-import", Context.MODE_PRIVATE).edit()
            .putString("history", history.toString())
    }

    fun updateOutputs(result: JSONObject) {
        vts = result.optString("vts", "idle")
        vmc = !result.isNull("vmc")
        val vmcFrames = result.optJSONObject("vmc")?.optLong("frames") ?: 0L
        val vtsFrames = result.optLong("vtsFrames")
        val inputActive = result.optBoolean("inputActive")
        bridgeMessage = result.optString("error").ifBlank {
            when {
                vts == "authorizing" -> "请在 VTube Studio 中授权 PSPL"
                vts == "connecting" -> "正在连接 VTube Studio"
                vts == "live" && result.has("vtsModelLoaded") && !result.optBoolean("vtsModelLoaded") ->
                    "VTS 已授权。请在 VTS 中载入 Live2D 模型。"
                !inputActive && (vts == "live" || vmc) -> "已就绪，等待 PSPL 动捕帧。"
                vts == "live" && vmc -> "VTS 已确认 ${vtsFrames} 帧 · VMC 已发送 ${vmcFrames} 帧"
                vts == "live" -> "VTS 已确认 ${vtsFrames} 帧"
                vmc -> "VMC 已发送 ${vmcFrames} 帧 · 等待 Warudo 应用"
                else -> "等待电脑连接"
            }
        }
    }

    fun show(vararg values: Pair<Int, Float>) {
        val raw = FloatArray(52)
        values.forEach { (index, value) -> raw[index] = value }
        publishFace(raw)
    }

    fun setFaceCapture(enabled: Boolean, bridge: DesktopBridge) {
        if (enabled) setNativeFaceCapture(false)
        faceCaptureJob?.cancel()
        faceCaptureEnabled = enabled
        faceCaptureStatus = if (enabled) "等待 PICO 互联面捕数据" else ""
        show()
        faceCaptureJob = if (enabled) motionScope.launch { receiveFaceCapture(bridge) } else null
    }

    fun onNativeFacePermissionDenied() {
        nativeFaceStatus = "系统面捕未获授权。请在系统设置中允许 PSPL 使用面部追踪，再开启系统面捕。"
    }

    /**
     * Reads the headset's own face tracking through PICO's public native client library.
     * Works in shared space without PC streaming; see [FaceCaptureNative].
     */
    fun setNativeFaceCapture(enabled: Boolean, context: Context? = null) {
        if (enabled && context?.checkSelfPermission(nativeFacePermission) != PackageManager.PERMISSION_GRANTED) {
            onNativeFacePermissionDenied()
            return
        }
        nativeFaceJob?.cancel()
        nativeFaceJob = null
        nativeLive2dBlink = null
        if (!enabled) {
            if (nativeFaceEnabled) FaceCaptureNative.stop()
            nativeFaceEnabled = false
            nativeFaceStatus = ""
            show()
            return
        }
        if (faceCaptureEnabled) {
            faceCaptureJob?.cancel()
            faceCaptureJob = null
            faceCaptureEnabled = false
            faceCaptureStatus = ""
        }
        if (!FaceCaptureNative.available) {
            nativeFaceEnabled = false
            nativeFaceStatus = "本机面捕不可用：native 库未加载"
            return
        }
        nativeFaceEnabled = true
        nativeFaceStatus = "正在启动系统面部追踪"
        nativeFaceJob = motionScope.launch {
            val started = FaceCaptureNative.start()
            android.util.Log.i("PSPLFace", "native start=$started")
            if (started != 0) {
                nativeFaceEnabled = false
                nativeFaceStatus = "系统面部追踪启动失败：$started"
                return@launch
            }
            val weights = FloatArray(72)
            var live = false
            var ticks = 0
            while (isActive && nativeFaceEnabled) {
                val result = FaceCaptureNative.read(weights)
                if (result == 0) {
                    val sample = shapeNativeFace(weights)
                    val raw = sample.coefficients
                    if (raw.all { it.isFinite() }) {
                        publishFace(raw, sample.live2dBlink)
                        if (!live) {
                            live = true
                            nativeFaceStatus = "系统面部追踪已连接"
                            android.util.Log.i("PSPLFace", "live blink=${raw[28]},${raw[38]} jaw=${raw[7]}")
                        }
                        if (++ticks % 15 == 0) {
                            android.util.Log.i("PSPLFace", "raw blink=${weights[28]},${weights[38]} | shaped=${raw[28]},${raw[38]}")
                        }
                    }
                } else if (!live) {
                    nativeFaceStatus = "等待面部数据（$result）"
                }
                delay(33)
            }
            FaceCaptureNative.stop()
        }
    }

    private suspend fun receiveFaceCapture(bridge: DesktopBridge) {
        while (faceCaptureEnabled) {
            val result = try {
                val status = bridge.request("face/status")
                if (status.optString("state") == "disabled") bridge.request("face/start", JSONObject())
                else status
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                null
            }
            if (!faceCaptureEnabled) break
            val coefficients = result?.optJSONObject("coefficients")
            val weights = coefficients?.let {
                FloatArray(channels.size) { index -> it.optDouble(channels[index]).toFloat() }
            }
            val live = result?.optString("state") == "live" && !weights.isNullOrInvalid()
            val status = when {
                live -> "真实面捕已连接"
                result == null -> "电脑桥接不可达"
                result.optString("state") == "disabled" -> "电脑桥接尚未启用 PICO 面捕"
                result.optString("state") == "error" -> result.optString("message", "面捕接收端启动失败")
                result.optLong("packets") > result.optLong("rejected") -> "PICO 互联面捕已断流"
                result.optLong("rejected") > 0 -> "收到 PICO 互联数据，但格式暂不兼容"
                result.optLong("heartbeats") > 0 -> "已连上 PICO 互联，等待表情帧"
                else -> "等待 PICO 互联面捕数据"
            }
            if (live && weights != null) publishFace(weights)
            else if (faceCaptureStatus != status) show()
            faceCaptureStatus = status
            delay(if (live) 33 else 300)
        }
    }

    /**
     * Reads head 6DoF from the system tracking service through the same public native client
     * path used for face capture. Works in shared space; the SDK provider refuses there.
     */
    fun setNativeHeadTracking(enabled: Boolean) {
        nativeHeadJob?.cancel()
        nativeHeadJob = null
        if (!enabled) {
            nativeHeadEnabled = false
            nativeHeadStatus = ""
            liveHead = null
            nativeHeadPose = null
            nativeHandsJob?.cancel()
            nativeHandsJob = null
            nativeHands = emptyMap()
            return
        }
        if (!FaceCaptureNative.available) {
            nativeHeadEnabled = false
            nativeHeadStatus = "本机头追不可用：native 库未加载"
            return
        }
        nativeHeadEnabled = true
        nativeHeadStatus = "正在启动头追"
        headOriginPos = null
        headOriginRot = null
        nativeHeadJob = motionScope.launch {
            val started = FaceCaptureNative.headStart()
            android.util.Log.i("PSPLHead", "nativeHead start=$started")
            if (started != 0) {
                nativeHeadEnabled = false
                nativeHeadStatus = "头追启动失败：$started"
                return@launch
            }
            val pose = FloatArray(7)
            var live = false
            while (isActive && nativeHeadEnabled) {
                val result = FaceCaptureNative.headRead(pose)
                if (result == 0) {
                    val rawPosition = Vector3(pose[0], pose[1], pose[2])
                    // The tracker reports the quaternion as (w, x, y, z): the first component is
                    // the scalar part, which is why reading it as x produced ~180 deg rotations.
                    val quaternionW = pose[3]
                    val quaternionX = pose[4]
                    val quaternionY = pose[5]
                    val quaternionZ = pose[6]
                    val rawRotation = Quat(quaternionX, quaternionY, quaternionZ, quaternionW).normalize()
                    val correctedRotation = rawRotation
                    val lastPosition = smoothedHeadPos
                    val position = if (lastPosition == null) rawPosition else Vector3(
                        lastPosition.x + headSmoothing * (rawPosition.x - lastPosition.x),
                        lastPosition.y + headSmoothing * (rawPosition.y - lastPosition.y),
                        lastPosition.z + headSmoothing * (rawPosition.z - lastPosition.z),
                    )
                    val lastRotation = smoothedHeadRot
                    val rotation = if (lastRotation == null) correctedRotation else {
                        // q and -q are the same orientation. Keep the interpolation on the short arc.
                        val dot = lastRotation.x * correctedRotation.x + lastRotation.y * correctedRotation.y +
                            lastRotation.z * correctedRotation.z + lastRotation.w * correctedRotation.w
                        val sign = if (dot < 0f) -1f else 1f
                        Quat(
                            lastRotation.x + headSmoothing * (sign * correctedRotation.x - lastRotation.x),
                            lastRotation.y + headSmoothing * (sign * correctedRotation.y - lastRotation.y),
                            lastRotation.z + headSmoothing * (sign * correctedRotation.z - lastRotation.z),
                            lastRotation.w + headSmoothing * (sign * correctedRotation.w - lastRotation.w),
                        ).normalize()
                    }
                    smoothedHeadPos = position
                    smoothedHeadRot = rotation
                    nativeHeadPose = HeadMotion(position, rotation)
                    val basePosition = headOriginPos ?: position.also { headOriginPos = it }
                    val baseRotation = headOriginRot ?: rotation.also { headOriginRot = it }
                    val inverse = baseRotation.conjugate()
                    liveHead = HeadMotion(
                        inverse.rotateVector(position - basePosition),
                        (inverse * rotation).normalize(),
                    )
                    if (!live) {
                        live = true
                        nativeHeadStatus = "系统头追已连接"
                        android.util.Log.i("PSPLHead", "live q=${pose[3]},${pose[4]},${pose[5]},${pose[6]}")
                    }
                } else if (!live) {
                    nativeHeadStatus = "等待头部数据（$result）"
                }
                delay(33)
            }
            liveHead = null
        }
        // Hand tracking is intentionally not wired: the wrist-only mapping looked unnatural,
        // so the arms stay at their resting pose and the torso follows the head instead.
    }

    private fun FloatArray?.isNullOrInvalid(): Boolean =
        this == null || size != 52 || any { !it.isFinite() || it !in 0f..1f }

    /** Re-anchor head tracking at the current pose, so the avatar faces forward again. */
    fun recenterHeadTracking() {
        headOriginPos = null
        headOriginRot = null
        smoothedHeadPos = null
        smoothedHeadRot = null
        handCalibration++
        if (nativeHeadEnabled) nativeHeadStatus = "已重新校准头追与手势基准"
    }

    /**
     * The tracker reports a resting eyelid value around 0.10-0.20, which reads as a permanent
     * half-blink. Remove that offset, then limit how far the VRM eyelid may travel: a full
     * closure makes the eye mesh collapse into the socket, so the blink saturates at
     * [blinkMax] instead of 1.0.
     */
    private fun shapeNativeFace(weights: FloatArray): NativeFaceSample {
        val raw = FloatArray(52) { index -> weights[index].coerceIn(0f, 1f) }
        // A wink leaks most of the closing value into the other channel (measured 0.30-0.67
        // while the real eye sat at 0.90). When one side is clearly ahead, treat the weaker
        // side as leakage instead of a real partial blink.
        val left = raw[blinkLeftChannel]
        val right = raw[blinkRightChannel]
        if (left > right + blinkWinkGap) {
            raw[blinkRightChannel] = (right - blinkLeak * left).coerceAtLeast(0f)
        } else if (right > left + blinkWinkGap) {
            raw[blinkLeftChannel] = (left - blinkLeak * right).coerceAtLeast(0f)
        }
        fun blinkAt(index: Int): Float {
            val normalized = ((raw[index] - blinkIdle) / blinkSpan).coerceIn(0f, 1f)
            return Math.pow(normalized.toDouble(), blinkGamma.toDouble()).toFloat()
        }
        val leftBlink = blinkAt(blinkLeftChannel)
        val rightBlink = blinkAt(blinkRightChannel)
        val live2dBlink = (nativeLive2dBlink ?: Live2dBlink()).follow(leftBlink, rightBlink)
        raw[blinkLeftChannel] = leftBlink * blinkMax
        raw[blinkRightChannel] = rightBlink * blinkMax
        raw[jawOpenChannel] = (raw[jawOpenChannel] * mouthGain).coerceIn(0f, 1f)
        return NativeFaceSample(smoothFace(raw), live2dBlink)
    }

    /** One-pole low-pass over the ARKit channels so the eye-look values stop jittering. */
    private fun smoothFace(raw: FloatArray): FloatArray {
        if (!facePrimed) {
            raw.copyInto(smoothedFace)
            facePrimed = true
            return raw.copyOf()
        }
        for (index in raw.indices) {
            smoothedFace[index] += faceSmoothing * (raw[index] - smoothedFace[index])
        }
        return smoothedFace.copyOf()
    }

    private fun publishFace(raw: FloatArray, live2dBlink: Live2dBlink? = null) {
        nativeLive2dBlink = live2dBlink
        frame = channels.mapIndexed { index, name -> name to raw[index] }.toMap()
        history = history.drop(1) + SignalSample(raw[7], max(raw[28], raw[38]))
    }

    fun animate() {
        val t = (SystemClock.elapsedRealtime() - started) / 1000f
        val blink = max(0f, 1f - abs((t + 0.6f) % 3.2f - 1.6f) / 0.15f)
        val jaw = 0.13f + abs(sin(t * 2.1f)) * 0.43f
        val smile = 0.16f + abs(sin(t * 0.9f)) * 0.36f
        show(7 to jaw, 19 to smile, 21 to smile, 28 to blink, 38 to blink)
    }
}

private data class NativeFaceSample(val coefficients: FloatArray, val live2dBlink: Live2dBlink)

internal data class Live2dBlink(val left: Float = 0f, val right: Float = 0f) {
    fun follow(left: Float, right: Float): Live2dBlink =
        Live2dBlink(followEye(left, this.left), followEye(right, this.right))

    private fun followEye(weight: Float, previous: Float): Float {
        // Let a natural blink reach the Cubism closed pose in one tracker sample.
        val closed = (weight / 0.82f).coerceIn(0f, 1f)
        if (closed >= previous) return closed
        val reopening = closed + (previous - closed) * 0.25f
        return if (reopening < 0.005f) 0f else reopening
    }
}

internal data class SavedAvatar(val file: File, val name: String, val live2d: Boolean, val vrm: Boolean = false)

internal data class SignalSample(val jaw: Float, val blink: Float)

