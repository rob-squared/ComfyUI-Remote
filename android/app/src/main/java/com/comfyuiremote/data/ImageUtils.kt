package com.comfyuiremote.data

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlin.math.min

class PreparedImage(
    val bytes: ByteArray,
    val mime: String,
    val fileName: String,
    val preview: ImageBitmap,
    val width: Int,
    val height: Int,
)

object ImageUtils {

    /**
     * Decodes a picture (EXIF orientation applied) and shrinks it so its height is at most [maxHeight].
     * PNGs stay PNG; everything else is sent as JPEG.
     */
    fun prepare(context: Context, uri: Uri, maxHeight: Int): PreparedImage {
        val resolver = context.contentResolver
        val srcMime = resolver.getType(uri).orEmpty()
        val isPng = srcMime.equals("image/png", ignoreCase = true) ||
            displayName(context, uri)?.endsWith(".png", ignoreCase = true) == true

        var bmp = ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            // Cheap power-of-two downsample first, keeping the shorter side >= maxHeight so the
            // exact resize below never upsamples, whichever way the photo is rotated.
            val minSide = min(info.size.width, info.size.height)
            var sample = 1
            while (minSide / (sample * 2) >= maxHeight) sample *= 2
            if (sample > 1) decoder.setTargetSampleSize(sample)
        }

        if (bmp.height > maxHeight) {
            val w = (bmp.width.toLong() * maxHeight / bmp.height).toInt().coerceAtLeast(1)
            val scaled = Bitmap.createScaledBitmap(bmp, w, maxHeight, true)
            if (scaled !== bmp) bmp.recycle()
            bmp = scaled
        }

        val out = ByteArrayOutputStream()
        bmp.compress(if (isPng) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG, 95, out)
        val ext = if (isPng) "png" else "jpg"
        return PreparedImage(
            bytes = out.toByteArray(),
            mime = if (isPng) "image/png" else "image/jpeg",
            fileName = "comfyremote_${System.currentTimeMillis()}.$ext",
            preview = bmp.asImageBitmap(),
            width = bmp.width,
            height = bmp.height,
        )
    }

    /** Saves the server's original file bytes to Pictures/ComfyUI Remote. */
    fun saveToGallery(context: Context, bytes: ByteArray, fileName: String): Uri {
        val mime = when (fileName.substringAfterLast('.', "").lowercase()) {
            "jpg", "jpeg" -> "image/jpeg"
            "webp" -> "image/webp"
            else -> "image/png"
        }
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
            put(MediaStore.Images.Media.MIME_TYPE, mime)
            put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/ComfyUI Remote")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val uri = resolver.insert(collection, values) ?: throw IOException("Couldn't create the file.")
        try {
            resolver.openOutputStream(uri)?.use { it.write(bytes) } ?: throw IOException("Couldn't open the file.")
            values.clear()
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
        return uri
    }

    fun displayName(context: Context, uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull()
}
