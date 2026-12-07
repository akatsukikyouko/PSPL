package com.pspl.spatiallive.content

import android.content.Context
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.pico.spatial.ui.design.Text
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URLDecoder
import java.util.Locale

private const val maxRequestHeaders = 8192

internal class ModelUploadHost {
    var status by mutableStateOf("")
        private set

    private class Session(val context: Context, val onUpload: (SavedAvatar) -> Unit) {
        var client: Socket? = null
    }

    private var session: Session? = null

    @Synchronized
    fun start(context: Context, onUpload: (SavedAvatar) -> Unit) {
        if (session != null) return
        session = Session(context, onUpload)
    }

    suspend fun serve(client: Socket, request: LocalWebRequest, input: InputStream) {
        try {
            if (request.method != "POST") throw UploadProblem("405 Method Not Allowed", "该方法不受支持。")
            val upload = synchronized(this) {
                val current = session ?: throw UploadProblem("503 Service Unavailable", "网页正在启动，请稍后重试。")
                if (current.client != null) throw UploadProblem("409 Conflict", "已有一个模型正在上传。")
                current.client = client
                current
            }
            try {
                receive(upload, client, request, input)
            } finally {
                synchronized(this) { upload.client = null }
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            val problem = when (error) {
                is UploadProblem -> error
                is SocketTimeoutException -> UploadProblem("408 Request Timeout", "传输超时，请重试。")
                is IllegalArgumentException -> UploadProblem("400 Bad Request", error.message ?: "模型格式不正确。")
                else -> UploadProblem("400 Bad Request", "无法读取完整模型，请检查文件后重试。")
            }
            runCatching { client.respondJson(problem.status, "error", problem.message.orEmpty()) }
        }
    }

    private suspend fun receive(upload: Session, client: Socket, request: LocalWebRequest, input: InputStream) {
        if (request.headers["origin"] != null && !request.hasLocalOrigin()) {
            throw UploadProblem("403 Forbidden", "请在 PSPL 绿幕网页中选择文件。")
        }
        if (request.headers["transfer-encoding"] != null || request.headers["content-type"] != "application/octet-stream") {
            throw UploadProblem("415 Unsupported Media Type", "请在网页中选择模型后上传。")
        }
        val length = request.headers["content-length"]?.toLongOrNull()
            ?: throw UploadProblem("411 Length Required", "无法确定模型文件大小。")
        if (length !in 1..maxAvatarBytes.toLong()) {
            throw UploadProblem("413 Content Too Large", "请选择不超过 512 MB 的模型文件。")
        }
        val directory = upload.context.filesDir
        if (length > directory.usableSpace) {
            throw UploadProblem("507 Insufficient Storage", "PICO 设备的可用空间不足。")
        }
        val name = request.headers["x-model-name"]?.let { URLDecoder.decode(it, Charsets.UTF_8.name()) }
        val avatar = importAvatar(directory, UploadBody(input, length), name)
        var saved = false
        try {
            withContext(Dispatchers.Main) {
                upload.onUpload(avatar)
                status = "已收到 ${avatar.name}，可在「最近使用」中打开。"
                saved = true
            }
        } finally {
            if (!saved) avatar.file.delete()
        }
        if (saved) client.respondJson("201 Created", "message", "已上传到 PSPL，可在「最近使用」中打开模型。")
    }
}

@Composable
internal fun LanModelUploadControls(state: StudioState) {
    Text("在电脑浏览器打开以下链接，可以上传模型。")
    state.greenWeb.link?.let { PcWebLink(it) }
    if (state.modelUpload.status.isNotBlank()) Text(state.modelUpload.status)
}

// USB-only sessions have no site-local address; the host reaches the device through adb forward.
private const val usbHost = "127.0.0.1"

internal fun localWebAddress(): String? =
    NetworkInterface.getNetworkInterfaces().toList().asSequence()
        .filter { it.isUp && !it.isLoopback }
        .flatMap { it.inetAddresses.toList().asSequence() }
        .filterIsInstance<Inet4Address>()
        .firstOrNull { it.isSiteLocalAddress }?.hostAddress

internal fun hasLanAddress(): Boolean = localWebAddress() != null

internal suspend fun advertisedWebAddress(context: Context): String {
    if (!Build.SUPPORTED_ABIS.contains("x86_64")) return localWebAddress() ?: usbHost
    val address = runCatching {
        DesktopBridge(context).request("local-address", target = DesktopHost()).optString("address")
    }
        .getOrElse {
            if (it is CancellationException) throw it
            ""
        }
    if (!address.matches(Regex("(?:[0-9]{1,3}\\.){3}[0-9]{1,3}"))) return usbHost
    return address
}

internal data class LocalWebRequest(val method: String, val path: String, val headers: Map<String, String>)

internal fun LocalWebRequest.hasLocalOrigin(): Boolean {
    val authority = headers["host"] ?: return false
    if (headers["origin"] != "http://$authority") return false
    val host = authority.substringBefore(':')
    if (host.equals("localhost", ignoreCase = true)) return true
    val parts = host.split('.').mapNotNull(String::toIntOrNull)
    if (!host.matches(Regex("[0-9]{1,3}(\\.[0-9]{1,3}){3}")) || parts.size != 4 || parts.any { it !in 0..255 }) return false
    return parts[0] in setOf(10, 127) ||
        (parts[0] == 192 && parts[1] == 168) ||
        (parts[0] == 172 && parts[1] in 16..31) ||
        (parts[0] == 169 && parts[1] == 254)
}

private class UploadProblem(val status: String, message: String) : IOException(message)

internal fun readLocalWebRequest(input: InputStream): LocalWebRequest {
    var remaining = maxRequestHeaders
    val deadline = System.nanoTime() + 12_000_000_000L
    fun line(): String = buildString {
        while (true) {
            if (remaining-- <= 0) throw UploadProblem("431 Request Header Fields Too Large", "请求头过长。")
            if (System.nanoTime() > deadline) throw SocketTimeoutException()
            when (val value = input.read()) {
                -1 -> throw EOFException()
                13 -> {
                    if (input.read() != 10) throw UploadProblem("400 Bad Request", "请求格式无效。")
                    break
                }
                in 32..126 -> append(value.toChar())
                else -> throw UploadProblem("400 Bad Request", "请求格式无效。")
            }
        }
    }
    val start = line().split(' ')
    if (start.size != 3 || start[2] !in listOf("HTTP/1.0", "HTTP/1.1")) {
        throw UploadProblem("400 Bad Request", "请求格式无效。")
    }
    val headers = mutableMapOf<String, String>()
    while (true) {
        val header = line()
        if (header.isEmpty()) break
        val separator = header.indexOf(':')
        if (separator < 1) throw UploadProblem("400 Bad Request", "请求头无效。")
        val name = header.substring(0, separator).lowercase(Locale.ROOT)
        if (!name.matches(Regex("[a-z0-9-]+")) || name in headers) {
            throw UploadProblem("400 Bad Request", "请求头无效。")
        }
        headers[name] = header.substring(separator + 1).trim()
    }
    return LocalWebRequest(start[0], start[1], headers)
}

private class UploadBody(private val source: InputStream, private var remaining: Long) : InputStream() {
    private val deadline = System.nanoTime() + 600_000_000_000L
    override fun read(): Int {
        if (remaining == 0L) return -1
        if (System.nanoTime() > deadline) throw SocketTimeoutException()
        val value = source.read()
        if (value < 0) throw EOFException()
        remaining--
        return value
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (remaining == 0L) return -1
        if (System.nanoTime() > deadline) throw SocketTimeoutException()
        val count = source.read(buffer, offset, minOf(length.toLong(), remaining).toInt())
        if (count < 0) throw EOFException()
        remaining -= count
        return count
    }
}

private fun Socket.respondJson(status: String, key: String, message: String) =
    respond(status, "application/json; charset=utf-8", JSONObject().put(key, message).toString().toByteArray())

private fun Socket.respond(status: String, type: String, body: ByteArray) {
    val header = "HTTP/1.1 $status\r\nContent-Type: $type\r\nContent-Length: ${body.size}\r\n" +
        "Connection: close\r\nCache-Control: no-store\r\nReferrer-Policy: no-referrer\r\n" +
        "X-Content-Type-Options: nosniff\r\n" +
        "Content-Security-Policy: default-src 'none'; style-src 'unsafe-inline'; script-src 'unsafe-inline'; " +
        "connect-src 'self'; form-action 'none'; frame-ancestors 'none'; base-uri 'none'\r\n\r\n"
    val output = getOutputStream()
    output.write(header.toByteArray(Charsets.US_ASCII))
    output.write(body)
    output.flush()
}
