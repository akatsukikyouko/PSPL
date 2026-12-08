package com.pspl.spatiallive.content

import android.content.Context
import android.os.SystemClock
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.Properties
import java.util.UUID
import java.util.concurrent.TimeUnit

private const val biliApi = "https://live-open.biliapi.com/v2/app"
private const val psplBiliApi = "https://himesakazone.cc/PSPL/bilibili"
private const val heartbeatPeriod = 20_000L
private const val socketTimeout = 45_000L

internal class BilibiliFailure(message: String) : IllegalStateException(message)

private class BilibiliProject(val id: Long, val key: String, val secret: String)

internal class BilibiliChat(context: Context) {
    private val identity = context.getSharedPreferences("chat-identity", Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val client = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .callTimeout(8, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()
    private var session: Session? = null
    private var status = "idle"
    private var info = ""
    private val messages = ArrayDeque<JSONObject>()
    private val project = loadProject(context)

    private class Session {
        val started = CompletableDeferred<Unit>()
        val ended = CompletableDeferred<Unit>()
        val packets = Channel<ByteString>(64)
        var gameId = ""
        var room = ""
        var remoteToken = ""
        var stopping = false
        var lastHeartbeat = 0L
    }

    private fun loadProject(context: Context): BilibiliProject? {
        val bundled = runCatching {
            val settings = Properties()
            context.assets.open("bilibili-project.properties").use { settings.load(it) }
            BilibiliProject(
                settings.getProperty("BILIBILI_APP_ID").toLong(),
                settings.getProperty("BILIBILI_ACCESS_KEY_ID"),
                settings.getProperty("BILIBILI_ACCESS_KEY_SECRET"),
            )
        }.getOrNull()?.takeIf { it.id > 0 && it.key.isNotBlank() && it.secret.isNotBlank() }
        if (bundled != null) return bundled
        return runCatching {
            val data = JSONObject(File(context.noBackupFilesDir, "bilibili-project.json").readText())
            BilibiliProject(data.getLong("appId"), data.getString("accessKey"), data.getString("secret"))
        }.getOrNull()?.takeIf { it.id > 0 && it.key.isNotBlank() && it.secret.isNotBlank() }
    }

    fun savedChatIdentity() = identity.getString("code", "").orEmpty()

    fun browserChatIdentity(key: String?): String {
        if (key.isNullOrEmpty()) return ""
        val saved = identity.all
        return if (key == saved["browser-key"]) (saved["code"] as? String).orEmpty() else ""
    }

    private fun rememberIdentity(code: String, browserKey: String?) {
        val editor = identity.edit().putString("code", code)
        if (browserKey != null || code != savedChatIdentity()) editor.putString("browser-key", browserKey)
        editor.apply()
    }

    suspend fun status(): JSONObject = withContext(Dispatchers.Main.immediate) { snapshot() }

    suspend fun start(code: String, browserKey: String? = null): JSONObject = withContext(Dispatchers.Main.immediate) {
        val cleanCode = code.trim()
        if (cleanCode.isEmpty() || cleanCode.length > 128) throw BilibiliFailure("请输入有效的主播身份码。")
        if (session != null) throw BilibiliFailure("已有弹幕会话，请先断开连接。")
        val current = Session()
        session = current
        status = "connecting"
        info = ""
        messages.clear()
        scope.launch { connect(current, cleanCode, browserKey) }
        current.started.await()
        snapshot()
    }

    suspend fun stop(): JSONObject = withContext(Dispatchers.Main.immediate) {
        val current = session
        if (current != null) {
            current.stopping = true
            status = "stopping"
            current.packets.close()
            current.ended.await()
        } else {
            status = "idle"
            info = ""
            messages.clear()
        }
        snapshot()
    }

    private fun snapshot() = JSONObject()
        .put("status", status)
        .put("info", info)
        .put("room", session?.room.orEmpty())
        .put("configured", true)
        .put("messages", JSONArray(messages.toList()))

    private suspend fun connect(current: Session, code: String, browserKey: String?) {
        var failure = ""
        try {
            val data = request(current, "start", JSONObject().put("code", code))
            current.remoteToken = data.optString("pspl_session")
            current.gameId = data.optJSONObject("game_info")?.optString("game_id").orEmpty()
            current.room = data.optJSONObject("anchor_info")?.optString("room_id").orEmpty()
            if (current.stopping) return
            val endpointInfo = data.optJSONObject("websocket_info")
            val links = endpointInfo?.optJSONArray("wss_link") ?: JSONArray()
            val endpoint = (0 until links.length()).asSequence().map { links.optString(it) }
                .firstOrNull { it.startsWith("wss://") }
            val auth = endpointInfo?.optString("auth_body").orEmpty()
            if (current.gameId.isEmpty() || endpoint == null || auth.isEmpty() || (project == null && current.remoteToken.isEmpty())) {
                throw BilibiliFailure("哔哩哔哩未返回完整的弹幕连接信息。")
            }
            receive(current, endpoint, auth) {
                rememberIdentity(code, browserKey)
                current.started.complete(Unit)
            }
        } catch (error: Exception) {
            if (!current.stopping) {
                failure = when (error) {
                    is BilibiliFailure -> error.message.orEmpty()
                    is TimeoutCancellationException -> "哔哩哔哩弹幕认证超时。"
                    else -> "哔哩哔哩弹幕连接中断，请重新连接。"
                }
            }
        } finally {
            current.packets.cancel()
            current.started.completeExceptionally(BilibiliFailure(failure.ifEmpty { "弹幕连接已取消。" }))
            status = "stopping"
            withContext(NonCancellable) {
                if (current.gameId.isNotEmpty() || current.remoteToken.isNotEmpty()) {
                    try {
                        request(current, "end", JSONObject().put("game_id", current.gameId))
                    } catch (error: Exception) {
                        if (failure.isEmpty()) failure = "未能通知哔哩哔哩结束场次，请稍后再连接。"
                    }
                }
                session = null
                status = if (failure.isEmpty()) "idle" else "error"
                info = failure
                if (failure.isEmpty()) messages.clear()
                current.ended.complete(Unit)
            }
        }
    }

    private suspend fun receive(
        current: Session,
        endpoint: String,
        auth: String,
        onAuthenticated: () -> Unit,
    ) = coroutineScope {
        val socket = client.newWebSocket(Request.Builder().url(endpoint).build(), object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (!webSocket.send(encodeBiliPacket(7, auth).toByteString())) {
                    current.packets.close(BilibiliFailure("无法发送哔哩哔哩弹幕认证。"))
                }
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                if (current.packets.trySend(bytes).isFailure) {
                    current.packets.close(BilibiliFailure("待处理的弹幕过多，请重新连接。"))
                }
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                current.packets.close(BilibiliFailure("哔哩哔哩已关闭弹幕连接。"))
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                current.packets.close(BilibiliFailure("无法保持与哔哩哔哩的弹幕连接。"))
            }
        })
        try {
            withTimeout(8_000) {
                while (status == "connecting") handlePackets(current, current.packets.receive())
            }
            if (current.stopping) return@coroutineScope
            sendHeartbeat(socket)
            onAuthenticated()
            val heartbeat = launch {
                while (isActive) {
                    delay(heartbeatPeriod)
                    if (SystemClock.elapsedRealtime() - current.lastHeartbeat > socketTimeout) {
                        current.packets.close(BilibiliFailure("哔哩哔哩弹幕心跳超时。"))
                        break
                    }
                    try {
                        sendHeartbeat(socket)
                        request(current, "heartbeat", JSONObject().put("game_id", current.gameId), includeAppId = false)
                    } catch (error: BilibiliFailure) {
                        current.packets.close(error)
                        break
                    }
                }
            }
            try {
                for (packet in current.packets) {
                    if (current.stopping) break
                    handlePackets(current, packet)
                }
            } finally {
                heartbeat.cancel()
            }
        } finally {
            socket.close(1000, null)
        }
    }

    private fun sendHeartbeat(socket: WebSocket) {
        if (!socket.send(encodeBiliPacket(2).toByteString())) throw BilibiliFailure("无法发送哔哩哔哩弹幕心跳。")
    }

    private suspend fun handlePackets(current: Session, bytes: ByteString) {
        val packets = withContext(Dispatchers.Default) {
            buildList {
                decodeBiliPackets(bytes.toByteArray()) { operation, payload -> add(operation to payload) }
            }
        }
        for ((operation, payload) in packets) {
            if (current.stopping) break
            when (operation) {
                8 -> {
                    if (JSONObject(payload.decodeToString()).optInt("code", -1) != 0) {
                        throw BilibiliFailure("哔哩哔哩弹幕认证失败。")
                    }
                    status = "live"
                    current.lastHeartbeat = SystemClock.elapsedRealtime()
                }
                3 -> current.lastHeartbeat = SystemClock.elapsedRealtime()
                5 -> {
                    val message = JSONObject(payload.decodeToString())
                    when (message.optString("cmd")) {
                        "LIVE_OPEN_PLATFORM_INTERACTION_END" -> throw BilibiliFailure("哔哩哔哩已结束弹幕推送。")
                        "LIVE_OPEN_PLATFORM_DM" -> if (status == "live") {
                            val data = message.optJSONObject("data")
                            val text = data?.opt("msg") as? String
                            if (data != null && text != null) {
                                if (messages.size == 30) messages.removeFirst()
                                messages.addLast(JSONObject()
                                    .put("id", UUID.randomUUID().toString())
                                    .put("name", data.optString("uname").ifEmpty { "观众" }.take(80))
                                    .put("text", text.take(500)))
                            }
                        }
                    }
                }
            }
        }
    }

    private suspend fun request(
        current: Session,
        action: String,
        fields: JSONObject,
        includeAppId: Boolean = true,
    ): JSONObject = withContext(Dispatchers.IO) {
        val builder = Request.Builder().header("Accept", "application/json")
        if (project != null) {
            if (includeAppId) fields.put("app_id", project.id)
            val body = fields.toString()
            builder.url("$biliApi/$action").post(biliJsonBody(body))
            for ((name, value) in biliRequestHeaders(body, project.key, project.secret)) builder.header(name, value)
        } else {
            val body = if (action == "start") fields.toString() else "{}"
            builder.url("$psplBiliApi/$action").post(biliJsonBody(body))
            if (action != "start") builder.header("Authorization", "Bearer ${current.remoteToken}")
        }
        val response = try {
            client.newCall(builder.build()).execute()
        } catch (_: IOException) {
            throw BilibiliFailure(if (project == null) "头显无法连接 PSPL 弹幕服务，请检查网络。"
                else "头显无法连接哔哩哔哩开放平台，请检查头显网络。")
        }
        response.use {
            val result = runCatching { JSONObject(it.body?.string().orEmpty()) }.getOrNull()
            val code = result?.optInt("code", -1) ?: -1
            if (!it.isSuccessful || code != 0) {
                if (code == 4002) throw BilibiliFailure("B 站签名未通过（4002），请核对项目密钥。")
                if (code == 4011) throw BilibiliFailure("哔哩哔哩拒绝了请求的内容类型（4011）。")
                if (project == null) throw BilibiliFailure(result?.optString("message").orEmpty()
                    .ifBlank { "PSPL 弹幕服务暂未就绪（${it.code}）。" })
                throw BilibiliFailure("哔哩哔哩开放平台返回错误（${if (code == -1) it.code else code}）。")
            }
            result?.optJSONObject("data") ?: JSONObject()
        }
    }
}
