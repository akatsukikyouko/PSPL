package com.pspl.spatiallive.content

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.brotli.dec.BrotliInputStream
import java.io.ByteArrayInputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.HexFormat
import java.util.UUID
import java.util.zip.InflaterInputStream
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

private const val headerSize = 16
private const val packetLimit = 4 * 1024 * 1024
private val biliJsonType = "application/json".toMediaType()

// The Open Live gateway requires this exact media type. String.toRequestBody adds a charset.
internal fun biliJsonBody(body: String) = body.encodeToByteArray().toRequestBody(biliJsonType)

internal fun biliRequestHeaders(
    body: String,
    key: String,
    secret: String,
    timestamp: Long = System.currentTimeMillis() / 1000,
    nonce: String = UUID.randomUUID().toString(),
): Map<String, String> {
    val headers = sortedMapOf(
        "x-bili-accesskeyid" to key,
        "x-bili-content-md5" to HexFormat.of().formatHex(MessageDigest.getInstance("MD5").digest(body.encodeToByteArray())),
        "x-bili-signature-method" to "HMAC-SHA256",
        "x-bili-signature-nonce" to nonce,
        "x-bili-signature-version" to "1.0",
        "x-bili-timestamp" to timestamp.toString(),
    )
    val signature = Mac.getInstance("HmacSHA256").run {
        init(SecretKeySpec(secret.encodeToByteArray(), "HmacSHA256"))
        doFinal(headers.entries.joinToString("\n") { (name, value) -> "$name:$value" }.encodeToByteArray())
    }
    return headers + ("Authorization" to HexFormat.of().formatHex(signature))
}

internal fun encodeBiliPacket(operation: Int, text: String = ""): ByteArray {
    val payload = text.encodeToByteArray()
    return ByteBuffer.allocate(headerSize + payload.size)
        .putInt(headerSize + payload.size).putShort(headerSize.toShort())
        .putShort(1).putInt(operation).putInt(1).put(payload).array()
}

internal fun decodeBiliPackets(bytes: ByteArray, receive: (Int, ByteArray) -> Unit) =
    decodeBiliPackets(bytes, 0, receive)

private fun decodeBiliPackets(bytes: ByteArray, depth: Int, receive: (Int, ByteArray) -> Unit) {
    if (bytes.size > packetLimit || depth > 2) throw IOException("Invalid Bilibili packet size")
    val buffer = ByteBuffer.wrap(bytes)
    while (buffer.hasRemaining()) {
        val offset = buffer.position()
        if (buffer.remaining() < headerSize) throw IOException("Incomplete Bilibili packet header")
        val length = buffer.int
        val header = buffer.short.toInt() and 0xffff
        val version = buffer.short.toInt() and 0xffff
        val operation = buffer.int
        if (header < headerSize || length < header || length > bytes.size - offset) {
            throw IOException("Invalid Bilibili packet length")
        }
        buffer.position(offset + header)
        val payload = ByteArray(length - header).also { buffer.get(it) }
        when (version) {
            0, 1 -> receive(operation, payload)
            2, 3 -> {
                val input = ByteArrayInputStream(payload)
                val decoder = if (version == 2) InflaterInputStream(input) else BrotliInputStream(input)
                decodeBiliPackets(decoder.use { it.readNBytes(packetLimit + 1) }, depth + 1, receive)
            }
        }
    }
}
