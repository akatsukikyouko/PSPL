package com.pspl.spatiallive.content

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.os.Build
import android.os.SystemClock
import android.util.Base64
import android.util.Log
import android.webkit.ConsoleMessage
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.webkit.WebMessageCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.pico.spatial.ui.design.PicoTheme
import com.pico.spatial.ui.design.Text
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import org.json.JSONTokener
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.coroutines.resume

private const val avatarHost = "pspl-avatar.local"
internal const val officialCubismCoreUrl = "https://cubism.live2d.com/sdk-web/core/05/live2dcubismcore.min.js"
private const val modelAssets = "live2d-assets/"
private const val zoomCaptureIntervalMs = 33L
private const val headsetCaptureIntervalMs = 33L
private const val zoomCaptureWindowMs = 500L

@Composable
internal fun Live2dWindow(
    state: StudioState,
    modifier: Modifier = Modifier.fillMaxSize(),
    showControls: Boolean = true,
) {
    val source = state.live2dFile
    val emulator = Build.SUPPORTED_ABIS.contains("x86_64")
    val context = androidx.compose.ui.platform.LocalContext.current
    val started = remember(source) { SystemClock.elapsedRealtime() }
    var prepared by remember(source) { mutableStateOf<PreparedLive2d?>(null) }
    var webView by remember(source) { mutableStateOf<WebView?>(null) }
    var bitmap by remember(source) { mutableStateOf<ImageBitmap?>(null) }
    var message by remember(source) { mutableStateOf("正在准备 Live2D 模型…") }
    var rendererAvailable by remember(source) { mutableStateOf(true) }
    val useBinaryFrames = remember {
        !emulator && WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER) &&
            WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_ARRAY_BUFFER)
    }
    val binaryFrames = remember(source) { Channel<ByteArray>(Channel.CONFLATED) }
    LaunchedEffect(source) {
        try {
            prepared = PreparedLive2d.open(context, source)
            message = "正在加载 Live2D 角色…"
        } catch (error: Exception) {
            if (error is kotlinx.coroutines.CancellationException) throw error
            message = error.message ?: "无法准备 Live2D 模型。"
        }
    }

    androidx.compose.runtime.key(source) {
        Box(modifier, contentAlignment = Alignment.Center) {
            val model = prepared
            if (model != null && rendererAvailable) AndroidView(
                factory = { context ->
                    WebView(context).apply {
                        setBackgroundColor(Color.TRANSPARENT)
                        settings.javaScriptEnabled = true
                        settings.allowFileAccess = false
                        settings.allowContentAccess = false
                        webViewClient = LocalAvatarClient(context, model) {
                            rendererAvailable = false
                            bitmap = null
                            message = "Live2D 渲染器已退出，请重新打开角色窗口。"
                        }
                        webChromeClient = object : WebChromeClient() {
                            override fun onConsoleMessage(message: ConsoleMessage): Boolean {
                                android.util.Log.i("PSPLLive2D", "${message.messageLevel()} ${message.message()} @${message.lineNumber()}")
                                return true
                            }
                        }
                        if (useBinaryFrames) {
                            WebViewCompat.addWebMessageListener(this, "PSPLFramePort", setOf("https://$avatarHost")) {
                                    _, packet, _, mainFrame, _ ->
                                if (mainFrame && packet.type == WebMessageCompat.TYPE_ARRAY_BUFFER) {
                                    binaryFrames.trySend(packet.arrayBuffer)
                                }
                            }
                        }
                        loadUrl("https://$avatarHost/spatial-avatar.html")
                        webView = this
                    }
                },
                // Pixi draws in WebGL. The spatial panel composites the resulting Compose image.
                modifier = Modifier.size(1.dp),
                onRelease = { view ->
                    if (webView === view) webView = null
                    view.destroy()
                },
            )
            val visible = bitmap
            if (visible == null) Text(message, style = PicoTheme.typography.bodyLarge)
            else Image(visible, contentDescription = "悬浮角色", modifier = Modifier.fillMaxSize())
            if (showControls && model != null) {
                AvatarTrackingControls(state, Modifier.align(Alignment.BottomCenter))
            }
        }
    }

    LaunchedEffect(webView) {
        val view = webView ?: return@LaunchedEffect
        var needsThumbnail = source != null && withContext(Dispatchers.IO) { !avatarThumbnailFile(context, source).isFile }
        suspend fun savePreview(image: ImageBitmap) {
            if (source == null || !needsThumbnail) return
            needsThumbnail = false
            if (saveAvatarThumbnail(context, source, image.asAndroidBitmap())) state.thumbnailReady += source
        }
        val loadStarted = SystemClock.elapsedRealtime()
        var lastFrame = loadStarted
        var firstFrame = 0L
        var frameCount = 0
        var binary = useBinaryFrames
        var binaryMisses = 0
        var elapsedJs = 0.0
        var elapsedFrame = 0L
        var bust = state.faceView
        var zoomUntil = 0L
        while (isActive) {
            val frameStart = SystemClock.elapsedRealtime()
            if (state.faceView != bust) {
                bust = state.faceView
                zoomUntil = frameStart + zoomCaptureWindowMs
            }
            val snapshot = if (binary) "psplSendSnapshot" else "psplReadSnapshot"
            val data = withTimeoutOrNull(3_000L) {
                view.evaluateAvatarScript("${frameScript(state)} globalThis.$snapshot?.();")
            }
            val error = data?.takeIf { it.startsWith("error:") }
            val image = if (binary && data?.startsWith("sent:") == true) {
                val pixels = withTimeoutOrNull(450L) { binaryFrames.receive() }
                if (pixels == null && ++binaryMisses >= 2) {
                    binary = false
                    Log.w("PSPLLive2D", "Binary frame delivery timed out, switching to PNG")
                }
                if (pixels == null) null else {
                    binaryMisses = 0
                    elapsedJs += data.substringAfter(':').toDoubleOrNull() ?: 0.0
                    decodeBinaryAvatarFrame(pixels)
                }
            } else if (binary) null else data?.takeUnless { it == error }?.let { decodeAvatarFrame(it) }
            val frameTimeout = if (bitmap == null) 45_000L else 10_000L
            if (error != null || frameStart - lastFrame > frameTimeout) {
                message = error?.removePrefix("error:") ?: "Live2D 渲染超时，请重新打开角色窗口。"
                Log.w("PSPLLive2D", message)
                bitmap = null
                rendererAvailable = false
                break
            }
            if (image != null) {
                elapsedFrame += SystemClock.elapsedRealtime() - frameStart
                if (bitmap == null) {
                    firstFrame = frameStart
                    Log.i("PSPLLive2D", "First composited frame after ${frameStart - started} ms (binary=$binary)")
                }
                if (++frameCount == 61) {
                    val fps = 60_000.0 / (frameStart - firstFrame).coerceAtLeast(1)
                    Log.i("PSPLLive2D", "Preview throughput ${"%.1f".format(java.util.Locale.US, fps)} fps" +
                        " (binary=$binary, draw and readback ${(elapsedJs / frameCount).toInt()} ms," +
                        " frame processing ${elapsedFrame / frameCount} ms)")
                }
                lastFrame = frameStart
                bitmap = image
                savePreview(image)
            }
            val zooming = frameStart < zoomUntil
            val interval = when {
                zooming -> zoomCaptureIntervalMs
                emulator || bitmap == null -> 100L
                else -> headsetCaptureIntervalMs
            }
            val wait = interval - (SystemClock.elapsedRealtime() - frameStart)
            if (wait > 0) {
                if (zooming) delay(wait)
                else withTimeoutOrNull(wait) { snapshotFlow { state.faceView }.first { it != bust } }
            }
        }
    }
}

private suspend fun decodeBinaryAvatarFrame(data: ByteArray): ImageBitmap? = withContext(Dispatchers.Default) {
    if (data.size < 4) return@withContext null
    val buffer = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
    val width = buffer.short.toInt()
    val height = buffer.short.toInt()
    if (width !in 1..1024 || height !in 1..1024 || buffer.remaining() != width * height * 4) return@withContext null
    Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply {
        copyPixelsFromBuffer(buffer)
    }.asImageBitmap()
}

private suspend fun decodeAvatarFrame(data: String): ImageBitmap? = withContext(Dispatchers.Default) {
    runCatching {
        val png = Base64.decode(data, Base64.DEFAULT)
        BitmapFactory.decodeByteArray(png, 0, png.size)?.asImageBitmap()
    }.getOrNull()
}

private fun frameScript(state: StudioState): String {
    val head = state.headMotion
    val motion = if (head != null) JSONObject()
        .put("rotation", org.json.JSONArray(listOf(head.rotation.x, head.rotation.y, head.rotation.z, head.rotation.w)))
        .put("position", org.json.JSONArray(listOf(head.position.x, head.position.y, head.position.z))) else "null"
    return "globalThis.psplNativeFrame = ${JSONObject(state.live2dFrame)}; globalThis.psplUpdateFrame?.(globalThis.psplNativeFrame,${state.faceView},$motion);"
}

internal suspend fun WebView.evaluateAvatarScript(script: String): String? = suspendCancellableCoroutine { continuation ->
    evaluateJavascript(script) { result ->
        if (continuation.isActive) continuation.resume(runCatching { JSONTokener(result ?: "null").nextValue() as? String }.getOrNull())
    }
}

private class LocalAvatarClient(
    private val context: Context,
    private val model: PreparedLive2d,
    private val onRendererGone: () -> Unit,
) : WebViewClient() {
    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true

    override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
        onRendererGone()
        return true
    }

    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
        val uri = request.url
        android.util.Log.i("PSPLLive2D", "req ${uri.path}")
        if (!request.isForMainFrame && request.method == "GET" && uri.toString() == officialCubismCoreUrl) return null
        if (uri.scheme != "https" || uri.host != avatarHost) return missing()
        val path = uri.path?.removePrefix("/") ?: return missing()
        if (path == "live2d-model.json") {
            return response("application/json", "UTF-8", model.manifest.toString().byteInputStream(), request)
        }
        if (path.startsWith(modelAssets)) {
            val source = model.asset(path.removePrefix(modelAssets)) ?: return missing()
            val mime = when (source.extension) {
                "json" -> "application/json"
                "png" -> "image/png"
                "jpg", "jpeg" -> "image/jpeg"
                "webp" -> "image/webp"
                "mp3" -> "audio/mpeg"
                "ogg" -> "audio/ogg"
                "wav" -> "audio/wav"
                else -> "application/octet-stream"
            }
            return try {
                response(mime, "UTF-8".takeIf { source.extension == "json" }, source.inputStream(), request)
            } catch (_: IOException) { missing() }
        }
        val mime = when (path) {
            "spatial-avatar.html" -> "text/html"
            "spatial-avatar.mjs", "models.mjs", "tracking.mjs", "vendor/pixi.js", "vendor/cubism.js",
            "local/live2dcubismcore.min.js" -> "text/javascript"
            else -> return missing()
        }
        return try {
            response(mime, "UTF-8", context.assets.open(path), request)
        } catch (_: IOException) { missing() }
    }

    private fun response(mime: String, charset: String?, data: java.io.InputStream, request: WebResourceRequest) =
        WebResourceResponse(mime, charset, 200, "OK", mapOf("Cache-Control" to "no-store"),
            if (request.method == "HEAD") data.use { ByteArrayInputStream(byteArrayOf()) } else data)

    private fun missing() = WebResourceResponse("text/plain", "UTF-8", 404, "Not Found", emptyMap(), ByteArrayInputStream(byteArrayOf()))
}
