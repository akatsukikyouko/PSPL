package com.pspl.spatiallive.content

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.util.zip.ZipFile

internal const val maxAvatarBytes = 512 * 1024 * 1024
private const val maxLive2dArchiveBytes = 96 * 1024 * 1024

internal suspend fun copyAvatar(context: Context, uri: Uri): SavedAvatar = withContext(Dispatchers.IO) {
    val displayName = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
        if (it.moveToFirst()) it.getString(0) else null
    }
    val source = context.contentResolver.openInputStream(uri) ?: error("无法打开模型。")
    source.use { importAvatar(context.filesDir, it, displayName) }
}

internal fun importAvatar(directory: File, source: InputStream, displayName: String?): SavedAvatar {
    val file = File.createTempFile("pspl-avatar-", ".model", directory)
    try {
        val header = source.readNBytes(12)
        val live2d = header.size == 12 && header[0] == 80.toByte() && header[1] == 75.toByte() &&
            header[2] == 3.toByte() && header[3] == 4.toByte()
        require(live2d || (header.size == 12 && header.copyOfRange(0, 4).decodeToString() == "glTF")) {
            "请选择 Live2D ZIP、VRM 或 GLB 模型。"
        }
        val limit = if (live2d) maxLive2dArchiveBytes else maxAvatarBytes
        file.outputStream().buffered().use { output ->
            output.write(header)
            val buffer = ByteArray(65536)
            var total = header.size
            while (true) {
                val count = source.read(buffer)
                if (count < 0) break
                total += count
                require(total <= limit) { "模型超过 ${limit / (1024 * 1024)} MB。" }
                output.write(buffer, 0, count)
            }
        }
        if (live2d) ZipFile(file).use { archive ->
            val entryCount = archive.entries().asSequence().count { entry ->
                !entry.isDirectory && !entry.name.startsWith("__MACOSX/") && entry.name.endsWith(".model3.json", ignoreCase = true)
            }
            require(entryCount == 1) { "请选择只包含一个 .model3.json 的 Live2D ZIP。" }
        }
        val vrm = !live2d && file.inputStream().buffered().use { runCatching { it.readVrmLayout() != null }.getOrDefault(false) }
        val name = displayName?.trim()?.take(100)?.ifBlank { null } ?: "导入的模型"
        return SavedAvatar(file, name, live2d, vrm)
    } catch (error: Exception) {
        file.delete()
        throw error
    }
}
