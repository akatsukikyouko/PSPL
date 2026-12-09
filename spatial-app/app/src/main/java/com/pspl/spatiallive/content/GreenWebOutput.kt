package com.pspl.spatiallive.content

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.pico.spatial.core.math.Quat
import com.pico.spatial.core.math.Vector3
import com.pico.spatial.tracking.hand.HandPose
import com.pico.spatial.ui.design.Button
import com.pico.spatial.ui.design.Text
import com.pspl.spatiallive.platform.SpatialApplication
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.Closeable
import java.io.File
import java.io.InputStream
import java.io.IOException
import java.net.BindException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

internal const val greenWebPort = 8766
private val legacyPage = Regex("^/(?:u)?[0-9a-f]{4}/?$")
private const val chatCookie = "pspl-chat"
private const val greenWebInstructions = "PC连接：在PC浏览器中打开或OBS中添加以下网页源进行直播推流"

@Composable
internal fun GreenWebControls(state: StudioState) {
    val output = state.greenWeb
    if (output.status.isNotEmpty()) Text(output.status)
    output.link?.let { url ->
        PcWebLink(url, includeObs = true)
        Text("也可以在电脑网页上传模型。")
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PcWebLink(url: String, includeObs: Boolean = false) {
    val context = LocalContext.current
    fun copyLink(link: String) {
        context.getSystemService(ClipboardManager::class.java)
            ?.setPrimaryClip(ClipData.newPlainText("PSPL 网页链接", link))
    }
    Text(url)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = { copyLink(url) }) { Text("复制网页链接") }
        if (includeObs) Button(onClick = { copyLink("$url/?obs") }) { Text("复制 OBS 透明源链接") }
    }
}

internal class GreenWebOutput {
    var link by mutableStateOf<String?>(null)
        private set
    var status by mutableStateOf("")
        private set

    private var job: Job? = null

    fun start(context: Context, state: StudioState) {
        if (job?.isActive == true) return
        android.util.Log.i("PSPLGreen", "start requested lan=${hasLanAddress()}")
        status = "正在启动绿幕网页…"
        job = CoroutineScope(Dispatchers.Main).launch {
            try {
                GreenWebServer(context, state).use { server ->
                    link = withContext(Dispatchers.IO) { server.start() }
                    android.util.Log.i("PSPLGreen", "listening link=$link")
                    status = if (hasLanAddress()) {
                        greenWebInstructions
                    } else {
                        "$greenWebInstructions\nUSB 模式需要先在电脑执行 adb forward tcp:${server.port} tcp:${server.port}。"
                    }
                    coroutineScope {
                        launch {
                            snapshotFlow {
                                GreenSource(state.preferLive2d, state.live2dFile, state.selectedModel, state.builtInVrm)
                            }.collectLatest { source ->
                                server.updateModel(null, "正在准备角色…")
                                try {
                                    val model = prepareGreenModel(context, source)
                                    server.updateModel(model, "")
                                } catch (error: CancellationException) {
                                    throw error
                                } catch (error: Exception) {
                                    server.updateModel(null, error.message ?: "无法加载角色。")
                                }
                            }
                        }
                        while (isActive) {
                            server.publish(state)
                            delay(40)
                        }
                    }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                android.util.Log.e("PSPLGreen", "failed: ${error.message}", error)
                status = error.message ?: "无法启动绿幕网页。"
            } finally {
                link = null
                job = null
            }
        }
    }

}

private data class GreenSource(val live2d: Boolean, val live2dFile: File?, val modelFile: File?, val sample: BuiltInVrm?)

private data class GreenModel(
    val id: String,
    val live2d: PreparedLive2d? = null,
    val vrm: File? = null,
    val sample: BuiltInVrm? = null,
) {
    val kind get() = if (live2d != null) "live2d" else "vrm"
}

private suspend fun prepareGreenModel(context: Context, source: GreenSource): GreenModel {
    val id = UUID.randomUUID().toString()
    if (source.live2d) return GreenModel(id, live2d = PreparedLive2d.open(context, source.live2dFile))
    return withContext(Dispatchers.IO) {
        val file = source.modelFile
        if (file != null) {
            require(file.inputStream().buffered().use { it.readVrmLayout() } != null) { "请在 PSPL 中选择一个 VRM 或 Live2D 角色。" }
            GreenModel(id, vrm = file)
        } else {
            val sample = requireNotNull(source.sample) { "请在 PSPL 中选择一个 VRM 或 Live2D 角色。" }
            GreenModel(id, sample = sample)
        }
    }
}

private class GreenWebServer(private val context: Context, private val state: StudioState) : Closeable {
    private val chat = (context.applicationContext as SpatialApplication).bilibiliChat
    private lateinit var listener: ServerSocket
    val port get() = listener.localPort
    private val clients = mutableSetOf<Socket>()
    private val workers = ThreadPoolExecutor(8, 8, 0L, TimeUnit.MILLISECONDS, ArrayBlockingQueue(16))
    @Volatile private var model: GreenModel? = null
    @Volatile private var frame = "{}".toByteArray()
    private var modelStatus = "正在准备角色…"

    suspend fun start(): String {
        val address = advertisedWebAddress(context)
        listener = openListener()
        Thread(::accept, "PSPL green webpage").apply {
            isDaemon = true
            start()
        }
        return "http://$address:$port"
    }

    private fun openListener(): ServerSocket {
        for (candidate in greenWebPort until greenWebPort + 10) {
            try {
                return bindListener(candidate)
            } catch (_: BindException) {
                // Try the next short, predictable address.
            }
        }
        return bindListener(0)
    }

    private fun bindListener(port: Int): ServerSocket {
        val socket = ServerSocket()
        try {
            socket.reuseAddress = true
            socket.bind(InetSocketAddress("0.0.0.0", port), 16)
            return socket
        } catch (error: IOException) {
            runCatching { socket.close() }
            throw error
        }
    }

    fun updateModel(next: GreenModel?, status: String) {
        model = next
        modelStatus = status
    }

    fun publish(state: StudioState) {
        val current = model
        frame = webMotionFrame(state, state.faceView, live2d = current?.live2d != null)
            .put("model", current?.let { JSONObject().put("id", it.id).put("kind", it.kind) } ?: JSONObject.NULL)
            .put("status", modelStatus)
            .toString().toByteArray()
    }

    private fun accept() {
        while (!listener.isClosed) {
            val socket = runCatching { listener.accept() }.getOrNull() ?: break
            synchronized(clients) {
                if (listener.isClosed) {
                    socket.close()
                    return
                }
                clients += socket
            }
            try {
                workers.execute {
                    try { socket.use(::serve) }
                    catch (_: Exception) { /* Disconnected or unsupported HTTP client. */ }
                    finally { synchronized(clients) { clients -= socket } }
                }
            } catch (_: RejectedExecutionException) {
                runCatching { socket.close() }
                synchronized(clients) { clients -= socket }
            }
        }
    }

    override fun close() {
        if (::listener.isInitialized) runCatching { listener.close() }
        synchronized(clients) {
            clients.forEach { runCatching { it.close() } }
            clients.clear()
        }
        workers.shutdownNow()
    }

    private fun serve(socket: Socket) {
        val peer = socket.inetAddress
        if (!(peer.isLoopbackAddress || peer.isSiteLocalAddress || peer.isLinkLocalAddress)) return
        socket.soTimeout = 12000
        val input = socket.getInputStream().buffered()
        val request = readLocalWebRequest(input)
        val head = request.method == "HEAD"
        val route = request.path.substringBefore('?')
        val query = request.path.substringAfter('?', "")
        if (route == "/upload") return runBlocking { state.modelUpload.serve(socket, request, input) }
        if (route == "/models") return runBlocking { serveModels(socket, request, input) }
        if (route == "/chat") return runBlocking { serveChat(socket, request, input) }
        if (request.method != "GET" && !head) return socket.writeResponse("405 Method Not Allowed")
        if (legacyPage.matches(route)) {
            return socket.sendRedirect(if (query.isEmpty()) "/" else "/?$query")
        }
        if (route == "/report") {
            android.util.Log.i("PSPLGreen", "page $query")
            return socket.writeResponse("204 No Content")
        }
        if (route == "/") return socket.sendAsset("green-output.html", "text/html; charset=utf-8", head)
        if (route == "/frame") {
            return socket.writeResponse("200 OK", "application/json; charset=utf-8", frame.inputStream(), head)
        }
        staticGreenAssets[route]?.let { (file, type) -> return socket.sendAsset(file, type, head) }
        val current = model
        if (current != null) {
            val prefix = "/${current.id}/"
            if (current.live2d == null && route == prefix + "avatar.vrm") {
                val input = current.vrm?.inputStream() ?: context.assets.open(checkNotNull(current.sample).asset)
                return socket.writeResponse("200 OK", "model/gltf-binary", input, head)
            }
            val prepared = current.live2d
            if (prepared != null) {
                if (route == prefix + "manifest.json") {
                    return socket.writeResponse("200 OK", "application/json; charset=utf-8",
                        prepared.manifest.toString().byteInputStream(), head)
                }
                val assetsPath = prefix + "live2d-assets/"
                if (route.startsWith(assetsPath)) {
                    val file = prepared.asset(Uri.decode(route.removePrefix(assetsPath)))
                    if (file != null) return socket.writeResponse("200 OK", live2dWebType(file), file.inputStream(), head)
                }
            }
        }
        socket.writeResponse("404 Not Found")
    }

    private suspend fun serveModels(socket: Socket, request: LocalWebRequest, input: InputStream) {
        when (request.method) {
            "GET" -> {
                val models = withContext(Dispatchers.Main) {
                    JSONArray(state.avatars.map { avatar ->
                        JSONObject().put("id", avatar.file.name).put("name", avatar.name)
                            .put("format", if (avatar.live2d) "Live2D" else if (avatar.vrm) "VRM" else "GLB")
                    })
                }
                socket.writeJson("200 OK", JSONObject().put("models", models))
            }
            "DELETE" -> {
                val payload = readJsonMutation(socket, request, input) ?: return
                val removed = try {
                    withContext(Dispatchers.Main) { state.removeAvatar(context, payload.optString("id")) }
                } catch (error: IllegalStateException) {
                    return socket.writeJson("500 Internal Server Error", JSONObject().put("error", error.message))
                }
                if (removed) socket.writeResponse("204 No Content")
                else socket.writeJson("404 Not Found", JSONObject().put("error", "找不到这个自定义模型。"))
            }
            else -> socket.writeResponse("405 Method Not Allowed")
        }
    }

    private fun readJsonMutation(socket: Socket, request: LocalWebRequest, input: InputStream): JSONObject? {
        if (!request.hasLocalOrigin()) {
            socket.writeJson("403 Forbidden", JSONObject().put("error", "请在 PSPL 网页中操作。"))
            return null
        }
        val length = request.headers["content-length"]?.toIntOrNull() ?: 0
        if (length in 1..2048 && request.headers["transfer-encoding"] == null &&
            request.headers["content-type"]?.substringBefore(';') == "application/json"
        ) {
            try {
                val bytes = input.readNBytes(length)
                if (bytes.size == length) return JSONObject(bytes.decodeToString())
            } catch (_: Exception) { }
        }
        socket.writeJson("400 Bad Request", JSONObject().put("error", "请求格式无效。"))
        return null
    }

    private suspend fun serveChat(socket: Socket, request: LocalWebRequest, input: InputStream) {
        val browserKey = request.headers["cookie"]?.split(';')
            ?.firstNotNullOfOrNull { cookie -> cookie.trim().takeIf { it.startsWith("$chatCookie=") } }
            ?.substringAfter('=')
        val savedIdentity = chat.browserChatIdentity(browserKey)
        var rememberedKey: String? = null
        val next = when (request.method) {
            "GET" -> runCatching { chat.status() }
            "POST" -> {
                val payload = readJsonMutation(socket, request, input) ?: return
                when (payload.optString("action")) {
                    "connect" -> {
                        val suppliedCode = payload.optString("code").trim()
                        val identity = suppliedCode.ifEmpty { savedIdentity }
                        if (identity.isEmpty() || identity.length > 128) {
                            return socket.writeJson("400 Bad Request", JSONObject().put("error", "请输入主播身份码。"))
                        }
                        runCatching {
                            val key = if (suppliedCode.isNotEmpty()) UUID.randomUUID().toString() else null
                            val result = chat.start(identity, key)
                            rememberedKey = key
                            result
                        }
                    }
                    "disconnect" -> runCatching { chat.stop() }
                    else -> return socket.writeJson("400 Bad Request", JSONObject().put("error", "请求不受支持。"))
                }
            }
            else -> return socket.writeResponse("405 Method Not Allowed")
        }
        val result = next.getOrElse { error ->
            if (error is CancellationException) throw error
            val message = if (error is BilibiliFailure) error.message else "弹幕服务未能完成操作。"
            return socket.writeJson("502 Bad Gateway", JSONObject().put("error", message))
        }
        val response = JSONObject()
            .put("status", result.optString("status"))
            .put("info", result.optString("info"))
            .put("room", result.optString("room"))
            .put("configured", result.optBoolean("configured"))
            .put("hasSavedIdentity", chat.browserChatIdentity(rememberedKey ?: browserKey).isNotEmpty())
        val cookie = rememberedKey?.let { "$chatCookie=$it; Path=/chat; Max-Age=31536000; HttpOnly; SameSite=Strict" }
        socket.writeJson("200 OK", response, cookie)
    }

    private fun Socket.writeJson(status: String, body: JSONObject, cookie: String? = null) =
        writeResponse(status, "application/json; charset=utf-8", body.toString().byteInputStream(), cookie = cookie)

    private fun Socket.sendAsset(path: String, type: String, head: Boolean) {
        val data = runCatching { context.assets.open(path) }.getOrNull()
        if (data == null) writeResponse("404 Not Found") else writeResponse("200 OK", type, data, head)
    }

    private fun Socket.sendRedirect(location: String) {
        val header = "HTTP/1.1 302 Found\r\nLocation: $location\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
        getOutputStream().run {
            write(header.toByteArray(Charsets.US_ASCII))
            flush()
        }
    }

}

internal fun webMotionFrame(
    state: StudioState,
    bust: Boolean,
    includeHands: Boolean = true,
    live2d: Boolean = false,
): JSONObject {
    val head = state.headMotion?.let {
        JSONObject().put("position", it.position.json()).put("rotation", it.rotation.json())
    }
    val hands = when {
        !includeHands -> null
        state.handsEnabled && state.canTrackHands && state.liveHands != null -> state.liveHands?.let { tracked ->
            JSONObject().put("left", tracked.webHand(tracked.left)).put("right", tracked.webHand(tracked.right))
        }
        state.nativeHands.isNotEmpty() -> {
            val reference = state.headMotion
            val inverse = reference?.rotation?.conjugate()
            fun side(key: String): JSONObject {
                val sample = state.nativeHands[key] ?: return JSONObject()
                val wrist = sample.joints["WRIST"] ?: return JSONObject()
                val position = if (reference != null && inverse != null) {
                    inverse.rotateVector(wrist - reference.position)
                } else wrist
                val rotation = if (inverse != null) inverse * sample.wristRotation else sample.wristRotation
                return JSONObject()
                    .put("joints", JSONObject().put("WRIST", position.json()))
                    .put("wristRotation", rotation.json())
            }
            JSONObject().put("left", side("left")).put("right", side("right"))
        }
        else -> null
    }
    return JSONObject()
        .put("coefficients", JSONObject(if (live2d) state.live2dFrame else state.frame))
        .put("head", head ?: JSONObject.NULL)
        .put("hands", hands ?: JSONObject.NULL)
        .put("bust", bust)
        .put("yaw", state.modelYaw)
}

private fun TrackedHands.webHand(pose: HandPose?): JSONObject {
    val reference = head ?: return JSONObject()
    val tracked = pose ?: return JSONObject()
    val wrist = tracked.handJoints.firstOrNull { it.index.name == "WRIST" } ?: return JSONObject()
    val inverse = reference.rotation.conjugate()
    val joints = JSONObject()
    tracked.handJoints.forEach { joint ->
        joints.put(joint.index.name, inverse.rotateVector(joint.position - reference.position).json())
    }
    return JSONObject().put("joints", joints).put("wristRotation", (inverse * wrist.rotation).json())
}

private fun Vector3.json() = JSONArray(listOf(x, y, z))
private fun Quat.json() = JSONArray(listOf(x, y, z, w))

private fun live2dWebType(file: File): String = when (file.extension.lowercase()) {
    "json" -> "application/json"
    "png" -> "image/png"
    "jpg", "jpeg" -> "image/jpeg"
    "webp" -> "image/webp"
    "wav" -> "audio/wav"
    "mp3" -> "audio/mpeg"
    "ogg" -> "audio/ogg"
    else -> "application/octet-stream"
}

internal val staticGreenAssets = listOf(
    "green-output.mjs", "green-controls.mjs", "models.mjs", "tracking.mjs", "web-vrm-motion.mjs", "vrm-spring-clock.mjs", "vrm-spring-pose.mjs",
    "vendor/pixi.js", "vendor/cubism.js", "vendor/three.module.js", "vendor/three.core.js",
    "vendor/three-vrm.js", "vendor/loaders/GLTFLoader.js", "vendor/utils/BufferGeometryUtils.js",
    "local/live2dcubismcore.min.js",
).associate { "/$it" to (it to "application/javascript; charset=utf-8") }

internal const val greenWebContentSecurityPolicy =
    "default-src 'none'; script-src 'self' 'unsafe-inline' 'unsafe-eval' $officialCubismCoreUrl; " +
        "style-src 'unsafe-inline'; connect-src 'self' blob: data:; img-src 'self' blob: data:; " +
        "media-src 'self' blob: data:; worker-src 'self' blob:; base-uri 'none'; frame-ancestors 'none'"

private fun Socket.writeResponse(
    status: String,
    type: String = "text/plain",
    body: InputStream? = null,
    head: Boolean = false,
    cookie: String? = null,
) {
    body.use {
        val output = getOutputStream().buffered()
        val header = "HTTP/1.1 $status\r\nContent-Type: $type\r\nConnection: close\r\nCache-Control: no-store\r\n" +
            "Referrer-Policy: no-referrer\r\nX-Content-Type-Options: nosniff\r\n" +
            (cookie?.let { "Set-Cookie: $it\r\n" } ?: "") +
            "Content-Security-Policy: $greenWebContentSecurityPolicy\r\n\r\n"
        output.write(header.toByteArray(Charsets.US_ASCII))
        if (!head) it?.copyTo(output)
        output.flush()
    }
}
