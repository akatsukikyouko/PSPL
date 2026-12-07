package com.pspl.spatiallive.content

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.io.EOFException
import java.io.File
import java.io.FilterInputStream
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

private const val glbMagic = 0x46546c67
private const val jsonChunk = 0x4e4f534a
private const val binaryChunk = 0x004e4942
private val nativeVrmPreparation = Mutex()

// The Spatial renderer gets a device-sized copy of oversized textures. The source VRM is kept for web output.
internal suspend fun prepareNativeVrm(context: Context, source: File): File = nativeVrmPreparation.withLock {
    val textureLimit = if (Build.SUPPORTED_ABIS.contains("x86_64")) 2048 else 4096
    val cache = File(context.cacheDir, "native-vrm")
    check(cache.isDirectory || cache.mkdirs()) { "无法创建 VRM 渲染缓存。" }
    val output = File(cache, "${source.name}-${source.length()}-${source.lastModified()}-v1-$textureLimit.glb")
    if (output.isFile) return@withLock output
    val glb = readEmbeddedGlb(source) ?: return@withLock source
    val root = glb.json
    val images = root.optJSONArray("images") ?: return@withLock source
    val views = root.optJSONArray("bufferViews") ?: return@withLock source
    val buffer = root.optJSONArray("buffers")?.optJSONObject(0) ?: return@withLock source
    if (buffer.has("uri")) return@withLock source
    val replacements = mutableListOf<File>()
    var end = glb.binaryLength.toLong()
    try {
        for (index in 0 until images.length()) {
            val image = images.optJSONObject(index) ?: continue
            val type = image.optString("mimeType")
            val format = when (type) {
                "image/png" -> Bitmap.CompressFormat.PNG
                "image/jpeg" -> Bitmap.CompressFormat.JPEG
                else -> continue
            }
            val view = views.optJSONObject(image.optInt("bufferView", -1)) ?: continue
            if (view.optInt("buffer", -1) != 0) continue
            val offset = view.optLong("byteOffset")
            val length = view.optInt("byteLength")
            if (offset < 0 || length <= 0 || offset > glb.binaryLength.toLong() - length) continue
            val absolute = glb.binaryOffset + offset
            val decoded = resizeTexture(source, absolute, length, textureLimit) ?: continue
            val resized = File.createTempFile("texture-", ".bin", cache)
            replacements += resized
            try {
                check(resized.outputStream().buffered().use { decoded.compress(format, 92, it) }) { "无法保存缩小后的 VRM 贴图。" }
            } finally {
                decoded.recycle()
            }
            val resizedLength = resized.length()
            image.put("bufferView", views.length())
            views.put(JSONObject().put("buffer", 0).put("byteOffset", end).put("byteLength", resizedLength))
            end += align4(resizedLength)
        }
        if (replacements.isEmpty()) return@withLock source
        buffer.put("byteLength", end)
        val temporary = File.createTempFile("native-vrm-", ".glb", cache)
        try {
            writePreparedGlb(source, glb, temporary, replacements, end)
            check(temporary.renameTo(output)) { "无法保存 VRM 渲染缓存。" }
        } finally {
            temporary.delete()
        }
        output
    } finally {
        replacements.forEach { it.delete() }
    }
}

internal data class EmbeddedGlb(val json: JSONObject, val binaryOffset: Long, val binaryLength: Int)

internal fun readEmbeddedGlb(model: File): EmbeddedGlb? = RandomAccessFile(model, "r").use { file ->
    if (file.length() < 28) return null
    val head = ByteBuffer.wrap(ByteArray(20).also(file::readFully)).order(ByteOrder.LITTLE_ENDIAN)
    val jsonSize = head.getInt(12)
    if (head.getInt(0) != glbMagic || head.getInt(4) != 2 || head.getInt(16) != jsonChunk ||
        jsonSize !in 2..8 * 1024 * 1024 || 28L + jsonSize > file.length()
    ) return null
    val json = JSONObject(ByteArray(jsonSize).also(file::readFully).decodeToString().trimEnd('\u0000'))
    val binary = ByteBuffer.wrap(ByteArray(8).also(file::readFully)).order(ByteOrder.LITTLE_ENDIAN)
    val size = binary.getInt(0)
    if (binary.getInt(4) != binaryChunk || size < 0 || size % 4 != 0 || size > file.length() - file.filePointer) return null
    EmbeddedGlb(json, file.filePointer, size)
}

private fun resizeTexture(source: File, offset: Long, length: Int, limit: Int): Bitmap? {
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    source.openSection(offset, length.toLong()).use { BitmapFactory.decodeStream(it, null, options) }
    val edge = maxOf(options.outWidth, options.outHeight)
    if (edge <= limit) return null
    var sample = 1
    while (edge.toLong() > limit.toLong() * sample) sample *= 2
    options.inJustDecodeBounds = false
    options.inSampleSize = sample
    return source.openSection(offset, length.toLong()).use { BitmapFactory.decodeStream(it, null, options) }
        ?: error("无法读取超大 VRM 贴图。")
}

internal fun writePreparedGlb(source: File, glb: EmbeddedGlb, target: File, additions: List<File>, end: Long) {
    val json = glb.json.toString().toByteArray()
    val paddedJson = align4(json.size.toLong())
    val length = 28L + paddedJson + end
    require(length <= Int.MAX_VALUE) { "转换后的 VRM 超过可用文件大小。" }
    target.outputStream().buffered().use { output ->
        fun writeInts(vararg values: Int) {
            val bytes = ByteBuffer.allocate(values.size * 4).order(ByteOrder.LITTLE_ENDIAN)
            values.forEach { bytes.putInt(it) }
            output.write(bytes.array())
        }
        writeInts(glbMagic, 2, length.toInt(), paddedJson.toInt(), jsonChunk)
        output.write(json)
        repeat((paddedJson - json.size).toInt()) { output.write(0x20) }
        writeInts(end.toInt(), binaryChunk)
        source.openSection(glb.binaryOffset, glb.binaryLength.toLong()).use { it.copyTo(output, 65536) }
        for (addition in additions) {
            addition.inputStream().use { it.copyTo(output, 65536) }
            repeat((align4(addition.length()) - addition.length()).toInt()) { output.write(0) }
        }
    }
}

private fun align4(value: Long): Long = (value + 3) and -4L

private fun File.openSection(offset: Long, length: Long): InputStream {
    val source = inputStream()
    try {
        source.channel.position(offset)
    } catch (error: Exception) {
        source.close()
        throw error
    }
    return object : FilterInputStream(source) {
        private var remaining = length
        override fun read(): Int {
            if (remaining == 0L) return -1
            val value = source.read()
            if (value < 0) throw EOFException()
            remaining--
            return value
        }
        override fun read(target: ByteArray, offset: Int, count: Int): Int {
            if (count == 0) return 0
            if (remaining == 0L) return -1
            val read = source.read(target, offset, minOf(count.toLong(), remaining).toInt())
            if (read < 0) throw EOFException()
            remaining -= read
            return read
        }
        override fun skip(count: Long): Long {
            val skipped = source.skip(count.coerceIn(0L, remaining))
            remaining -= skipped
            return skipped
        }
        override fun available(): Int = minOf(remaining, source.available().toLong()).toInt()
    }.buffered()
}
