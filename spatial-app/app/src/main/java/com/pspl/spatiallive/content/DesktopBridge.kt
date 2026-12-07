package com.pspl.spatiallive.content

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

internal data class DesktopHost(val address: String = "", val token: String = "") {
    val local get() = address.isBlank()
    val authority get() = if (local) "127.0.0.1:4173" else "$address:4174"

    fun validate() {
        if (local) return
        val parts = address.split('.').mapNotNull { it.toIntOrNull() }
        val validIpv4 = address.matches(Regex("[0-9]{1,3}(\\.[0-9]{1,3}){3}")) && parts.size == 4 &&
            parts.all { it in 0..255 }
        require(validIpv4 && (parts[0] == 10 || (parts[0] == 192 && parts[1] == 168) ||
            (parts[0] == 172 && parts[1] in 16..31))) { "请输入电脑的局域网 IPv4 地址，例如 192.168.1.20。" }
        require(token.matches(Regex("[a-fA-F0-9]{32}"))) { "请从电脑的 PSPL 配对页复制完整配对密钥。" }
    }
}

internal class DesktopBridge(context: Context) {
    private val preferences = context.applicationContext.getSharedPreferences("desktop-bridge", Context.MODE_PRIVATE)

    fun host() = DesktopHost(preferences.getString("address", "").orEmpty(), preferences.getString("token", "").orEmpty())

    suspend fun configure(next: DesktopHost): JSONObject {
        next.validate()
        val status = request("output/status", target = next)
        preferences.edit().putString("address", next.address).putString("token", next.token).apply()
        return status
    }

    suspend fun request(path: String, body: JSONObject? = null, target: DesktopHost = host()): JSONObject =
        withContext(Dispatchers.IO) {
            target.validate()
            val connection = URL("http://${target.authority}/api/$path").openConnection() as HttpURLConnection
            try {
                connection.connectTimeout = 1200
                connection.readTimeout = if (path == "output/frame") 1500 else 10000
                connection.instanceFollowRedirects = false
                if (!target.local) connection.setRequestProperty("Authorization", "Bearer ${target.token}")
                if (body != null) {
                    connection.requestMethod = "POST"
                    connection.doOutput = true
                    connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                    connection.outputStream.use { it.write(body.toString().encodeToByteArray()) }
                }
                val ok = connection.responseCode in 200..299
                val stream = if (ok) connection.inputStream else connection.errorStream
                val data = JSONObject(stream?.bufferedReader()?.use { it.readText() } ?: "{}")
                if (!ok) error(data.optString("error", "电脑桥接无法完成此操作。"))
                data
            } finally {
                connection.disconnect()
            }
        }
}
