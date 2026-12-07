package com.pspl.spatiallive.content

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import com.pico.spatial.ui.design.PicoTheme
import com.pico.spatial.ui.design.Text
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

private const val thumbnailSize = 192
private const val glbJsonLimit = 8 * 1024 * 1024
private val thumbnailReads = Semaphore(2)

@Composable
internal fun AvatarThumbnail(
    live2d: Boolean,
    modifier: Modifier,
    model: File? = null,
    name: String = "",
    thumbnailReady: Boolean = false,
) {
    val context = LocalContext.current
    val bitmap by produceState<ImageBitmap?>(null, model, live2d, thumbnailReady) {
        value = null
        value = withContext(Dispatchers.IO) {
            thumbnailReads.withPermit { runCatching {
                if (model != null) {
                    val path = avatarThumbnailFile(context, model)
                    when {
                        path.isFile -> BitmapFactory.decodeFile(path.path)?.asImageBitmap()
                        live2d -> null
                        else -> readVrmThumbnail(model)?.asImageBitmap()
                    }
                } else {
                    val files = if (live2d) listOf("spatial-live2d-thumb.png")
                        else listOf("spatial-avatar-thumb.png", "spatial-avatar-thumb.jpg")
                    files.firstNotNullOfOrNull { file ->
                        runCatching {
                            context.assets.open("local/$file").use {
                                BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = 2 })
                            }?.asImageBitmap()
                        }.getOrNull()
                    }
                }
            }.getOrNull() }
        }
    }
    val portrait = bitmap
    if (portrait != null) {
        Image(portrait, null, modifier.clip(CircleShape), contentScale = ContentScale.Crop)
    } else {
        val initial = name.firstOrNull { it.isLetterOrDigit() }?.uppercase() ?: if (live2d) "2D" else "3D"
        Box(
            modifier.clip(CircleShape).background(if (live2d) Color(0xFF47375C) else Color(0xFF29455F)),
            contentAlignment = Alignment.Center,
        ) {
            Text(initial, color = Color.White, style = PicoTheme.typography.labelMedium)
        }
    }
}

internal fun avatarThumbnailFile(context: Context, model: File): File =
    File(File(context.filesDir, "avatar-thumbnails"), model.name + ".png")

internal suspend fun saveAvatarThumbnail(context: Context, model: File, image: Bitmap): Boolean = withContext(Dispatchers.IO) {
    val file = avatarThumbnailFile(context, model)
    if (file.isFile) return@withContext true
    if (!(file.parentFile?.mkdirs() == true || file.parentFile?.isDirectory == true)) return@withContext false
    val temp = File.createTempFile("thumbnail-", ".png", file.parentFile)
    try {
        val side = minOf(image.width, (image.height * .52f).toInt()).coerceAtLeast(1)
        val left = (image.width - side) / 2
        val top = ((image.height * .36f - side / 2).toInt()).coerceIn(0, image.height - side)
        val crop = Bitmap.createBitmap(image, left, top, side, side)
        try {
            val thumbnail = Bitmap.createScaledBitmap(crop, thumbnailSize, thumbnailSize, true)
            try {
                temp.outputStream().use { thumbnail.compress(Bitmap.CompressFormat.PNG, 100, it) } &&
                    (temp.renameTo(file) || file.isFile)
            } finally {
                if (thumbnail !== crop) thumbnail.recycle()
            }
        } finally {
            if (crop !== image) crop.recycle()
        }
    } finally {
        temp.delete()
    }
}

private fun readVrmThumbnail(model: File): Bitmap? = RandomAccessFile(model, "r").use { file ->
    if (file.length() < 28) return null
    val header = ByteArray(20).also(file::readFully)
    val glb = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
    val size = glb.getInt(12)
    if (glb.getInt(0) != 0x46546c67 || glb.getInt(16) != 0x4e4f534a ||
        size !in 2..glbJsonLimit || 28L + size > file.length()
    ) return null
    val bytes = ByteArray(size).also(file::readFully)
    val root = JSONObject(bytes.decodeToString().trimEnd('\u0000'))
    val extensions = root.optJSONObject("extensions") ?: return null
    val vrm1 = extensions.optJSONObject("VRMC_vrm")
    val imageIndex = if (vrm1 != null) {
        vrm1.optJSONObject("meta")?.optInt("thumbnailImage", -1)
    } else {
        val texture = extensions.optJSONObject("VRM")?.optJSONObject("meta")?.optInt("texture", -1) ?: -1
        root.optJSONArray("textures")?.optJSONObject(texture)?.optInt("source", -1)
    } ?: return null
    val viewIndex = root.optJSONArray("images")?.optJSONObject(imageIndex)?.optInt("bufferView", -1) ?: return null
    val view = root.optJSONArray("bufferViews")?.optJSONObject(viewIndex) ?: return null
    val length = view.optInt("byteLength")
    val offset = view.optLong("byteOffset")
    val binaryHeader = ByteArray(8).also(file::readFully)
    val binary = ByteBuffer.wrap(binaryHeader).order(ByteOrder.LITTLE_ENDIAN)
    if (view.optInt("buffer") != 0 || binary.getInt(4) != 0x004e4942 || length !in 1..glbJsonLimit ||
        offset < 0 || offset > binary.getInt(0).toLong() - length || offset > file.length() - file.filePointer - length
    ) return null
    file.seek(file.filePointer + offset)
    val image = ByteArray(length).also(file::readFully)
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(image, 0, image.size, options)
    if (options.outWidth < 1 || options.outHeight < 1) return null
    options.inJustDecodeBounds = false
    options.inSampleSize = Integer.highestOneBit((maxOf(options.outWidth, options.outHeight) / thumbnailSize).coerceAtLeast(1))
    BitmapFactory.decodeByteArray(image, 0, image.size, options)
}
