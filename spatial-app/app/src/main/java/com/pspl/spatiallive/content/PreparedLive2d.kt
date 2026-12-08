package com.pspl.spatiallive.content

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.security.MessageDigest
import java.text.Normalizer
import java.util.zip.ZipInputStream

internal const val live2dSampleAsset = "local/spatial-avatar.zip"
internal const val preparedSampleAsset = "local/spatial-live2d-prepared.zip"
internal val live2dSampleAssets = listOf(preparedSampleAsset, "models/dafeyu.zip", live2dSampleAsset)
private const val maxExpandedBytes = 96L * 1024 * 1024
private const val atlasLimit = 4096
private val prepareLock = Mutex()

internal class PreparedLive2d private constructor(
    private val directory: File,
    val manifest: JSONObject,
) {
    fun asset(path: String): File? {
        val name = manifest.getJSONObject("files").optString(normalizePath(path))
        return name.takeIf { it.isNotEmpty() }?.let { File(directory, it) }
    }

    companion object {
        suspend fun open(context: Context, source: File?): PreparedLive2d = withContext(Dispatchers.IO) {
            prepareLock.withLock {
                val started = SystemClock.elapsedRealtime()
                val root = File(if (source == null) context.cacheDir else context.filesDir, "live2d-prepared-v1")
                check(root.isDirectory || root.mkdirs()) { "无法创建 Live2D 本地缓存。" }
                val version = source?.let { "${it.name}:${it.length()}:${it.lastModified()}" }
                    ?: "sample:${File(context.applicationInfo.sourceDir).lastModified()}"
                val target = File(root, version.byteInputStream().use(::sha256))
                val manifest = File(target, "manifest.json")
                if (manifest.isFile) {
                    val result = runCatching {
                        val saved = JSONObject(manifest.readText())
                        val files = saved.getJSONObject("files")
                        check(files.keys().asSequence().all { File(target, files.getString(it)).isFile })
                        PreparedLive2d(target, saved)
                    }.getOrNull()
                    if (result != null) {
                        Log.i("PsplLive2d", "Prepared model reused in ${SystemClock.elapsedRealtime() - started} ms")
                        return@withLock result
                    }
                    target.deleteRecursively()
                }
                val pending = Files.createTempDirectory(root.toPath(), "preparing-").toFile()
                try {
                    val input = source?.inputStream()
                        ?: live2dSampleAssets.firstNotNullOfOrNull { path ->
                            runCatching { context.assets.open(path) }.getOrNull()
                        } ?: error("包内没有 Live2D 示例。")
                    val prepared = input.use { extract(context, it, pending) }
                    File(pending, manifest.name).writeText(prepared.toString())
                    check(pending.renameTo(target)) { "无法保存已处理的 Live2D 模型。" }
                    Log.i("PsplLive2d", "Prepared model saved in ${SystemClock.elapsedRealtime() - started} ms")
                    PreparedLive2d(target, prepared)
                } finally {
                    if (pending.exists()) pending.deleteRecursively()
                }
            }
        }
    }
}

private fun extract(context: Context, input: InputStream, directory: File): JSONObject {
    val files = mutableMapOf<String, File>()
    val buffer = ByteArray(64 * 1024)
    var expanded = 0L
    ZipInputStream(input.buffered()).use { zip ->
        while (true) {
            val entry = zip.nextEntry ?: break
            val path = normalizePath(entry.name).split('/').filterNot { it == "." }.joinToString("/")
            val extension = path.substringAfterLast('.', "").lowercase()
            val keep = !entry.isDirectory && extension in imageAndModelExtensions &&
                path.split('/').none { it == "__MACOSX" || it.startsWith("._") }
            if (keep) require(path.split('/').none { it.isEmpty() || it == ".." } && '\\' !in path && path !in files) {
                "Live2D ZIP 包含重复或无效路径。"
            }
            val file = if (keep) File(directory, "${files.size}.$extension") else null
            file?.outputStream()?.buffered().use { output ->
                while (true) {
                    val count = zip.read(buffer)
                    if (count < 0) break
                    expanded += count
                    require(expanded <= maxExpandedBytes) { "Live2D 模型解压后超过 96 MB。" }
                    output?.write(buffer, 0, count)
                }
            }
            if (file != null) files[path] = file
        }
    }
    val settings = files.keys.singleOrNull { it.endsWith(".model3.json", ignoreCase = true) }
        ?: error("请选择只包含一个 .model3.json 的 Live2D ZIP。")
    val references = JSONObject(files.getValue(settings).readText().removePrefix("\uFEFF")).getJSONObject("FileReferences")
    val parent = java.nio.file.Paths.get(settings).parent
    fun resolve(ref: String): String = normalizePath(
        (parent ?: java.nio.file.Paths.get("")).resolve(ref.replace('\\', '/')).normalize().toString(),
    )
    val moc = files[resolve(references.getString("Moc"))] ?: error("Live2D ZIP 缺少 MOC3 文件。")
    val textures = references.getJSONArray("Textures")
    for (index in 0 until textures.length()) {
        val path = resolve(textures.getString(index))
        val file = files[path] ?: error("Live2D ZIP 缺少贴图。")
        files[path] = prepareAtlas(file)
    }
    val profile = runCatching {
        val source = context.assets.open("local/live2d-overrides.json").bufferedReader().use { it.readText() }
        JSONObject(source).optJSONObject(settings.substringAfterLast('/'))
    }.getOrNull()
    val hiddenParts = profile?.takeIf { moc.inputStream().use(::sha256).equals(it.optString("mocSha256"), true) }
        ?.optJSONArray("hiddenParts") ?: JSONArray()
    return JSONObject().put("settings", settings).put("hiddenParts", hiddenParts)
        .put("files", JSONObject(files.mapValues { it.value.name }))
}

private fun prepareAtlas(file: File): File {
    val dimensions = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.path, dimensions)
    val edge = maxOf(dimensions.outWidth, dimensions.outHeight)
    require(edge > 0) { "无法读取 Live2D 贴图。" }
    if (edge <= atlasLimit) return file
    val fit = atlasLimit.toDouble() / edge
    val options = BitmapFactory.Options().apply {
        inSampleSize = Integer.highestOneBit(edge / atlasLimit).coerceAtLeast(1)
    }
    val bitmap = BitmapFactory.decodeFile(file.path, options) ?: error("无法解码 Live2D 贴图。")
    val output = File(file.parentFile, "${file.nameWithoutExtension}-atlas.png")
    try {
        val scaled = Bitmap.createScaledBitmap(
            bitmap, (dimensions.outWidth * fit).toInt().coerceAtLeast(1),
            (dimensions.outHeight * fit).toInt().coerceAtLeast(1), true,
        )
        try {
            output.outputStream().use { check(scaled.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally {
            if (scaled !== bitmap) scaled.recycle()
        }
    } finally {
        bitmap.recycle()
    }
    file.delete()
    return output
}

private fun normalizePath(path: String) = Normalizer.normalize(path, Normalizer.Form.NFC)
private val imageAndModelExtensions = setOf("json", "moc3", "png", "jpg", "jpeg", "webp", "wav", "mp3", "ogg")

private fun sha256(input: InputStream): String {
    val digest = MessageDigest.getInstance("SHA-256")
    val bytes = ByteArray(64 * 1024)
    while (true) {
        val count = input.read(bytes)
        if (count < 0) break
        digest.update(bytes, 0, count)
    }
    return digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
}
