package com.pspl.spatiallive

import com.pspl.spatiallive.content.biliJsonBody
import com.pspl.spatiallive.content.biliRequestHeaders
import com.pspl.spatiallive.content.decodeBiliPackets
import com.pspl.spatiallive.content.encodeBiliPacket
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.util.Base64
import java.util.zip.DeflaterOutputStream

class BilibiliProtocolTest {
    @Test
    fun sendsExactlyApplicationJsonWithTheSignedUtf8Bytes() {
        val text = """{"code":"测试"}"""
        val body = biliJsonBody(text)
        val wire = Buffer()
        body.writeTo(wire)
        assertEquals("application/json", body.contentType().toString())
        assertEquals(text, wire.readUtf8())
    }

    @Test
    fun requestSignatureMatchesDesktopImplementation() {
        val headers = biliRequestHeaders(
            """{"code":"TEST","app_id":9100000000001}""",
            "test-key", "test-secret", 1700000000, "unit-test",
        )
        assertEquals("3b29729bb6a24b8ae7b95703aa28f38e", headers["x-bili-content-md5"])
        assertEquals("d34f8aca8cb83be0c2967bb9ada7770332b3a5e848b2964ccd71b6aaf497db53", headers["Authorization"])
    }

    @Test
    fun decodesConcatenatedPacketsWithZlibAndBrotli() {
        val expected = listOf(8 to """{"code":0}""", 5 to "测试弹幕")
        val uncompressed = encodeBiliPacket(8, expected[0].second) + encodeBiliPacket(5, expected[1].second)
        val zlib = ByteArrayOutputStream().let { buffer ->
            DeflaterOutputStream(buffer).use { it.write(uncompressed) }
            buffer.toByteArray()
        }
        val brotli = Base64.getDecoder().decode("GzUAaJ4HdqzYkBld4dGITnYfbKJsQmqyvA+mRHQyt5IXNuA8UA4pH0SuzuzAGkEjD2PjRBkpRg==")
        for ((version, compressed) in listOf(2 to zlib, 3 to brotli)) {
            val packet = ByteBuffer.allocate(16 + compressed.size)
                .putInt(16 + compressed.size).putShort(16).putShort(version.toShort())
                .putInt(5).putInt(1).put(compressed).array()
            val decoded = mutableListOf<Pair<Int, String>>()
            decodeBiliPackets(packet) { operation, payload -> decoded += operation to payload.decodeToString() }
            assertEquals(expected, decoded)
        }
    }

    @Test
    fun rejectsTruncatedPackets() {
        val bytes = encodeBiliPacket(5, "message").dropLast(1).toByteArray()
        assertThrows(IOException::class.java) { decodeBiliPackets(bytes) { _, _ -> } }
    }
}
