package com.iptvapp.screensaver

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import java.io.File

/**
 * Personal photos for the Ambient Photo Slideshow. The person picks them with Android's own photo
 * picker; MKTV keeps a screen-sized copy in its private storage (never uploaded, never in a
 * backup, never synced) and nothing else. Removing them deletes the copies.
 */
object ScreensaverPhotos {

    const val MAX_PHOTOS = 40
    /** The long side of a kept copy, in pixels: a 1080p screen's width. */
    const val MAX_SIDE = 1920

    private fun dir(context: Context) = File(context.filesDir, "screensaver_photos").apply { mkdirs() }

    fun list(context: Context): List<File> =
        dir(context).listFiles { f -> f.isFile && f.name.endsWith(".jpg") }.orEmpty().sortedBy { it.name }

    fun clear(context: Context) {
        dir(context).listFiles().orEmpty().forEach { it.delete() }
    }

    /** How much to shrink a [w]×[h] picture while decoding so its long side stays near [MAX_SIDE]. */
    fun sampleSize(w: Int, h: Int, maxSide: Int = MAX_SIDE): Int {
        var s = 1
        while (maxOf(w, h) / (s * 2) >= maxSide) s *= 2
        return s
    }

    /** Copies the picked photos in (oldest dropped past [MAX_PHOTOS]). Returns how many were added. Call off the main thread. */
    fun import(context: Context, uris: List<Uri>): Int {
        var added = 0
        val stamp = System.currentTimeMillis()
        for ((i, uri) in uris.withIndex()) {
            try {
                val bmp = decode(context, uri) ?: continue
                val out = File(dir(context), "p_${stamp}_${"%03d".format(i)}.jpg")
                out.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 86, it) }
                bmp.recycle()
                added++
            } catch (_: Exception) { /* an unreadable photo is skipped */ } catch (_: OutOfMemoryError) { }
        }
        val all = list(context)
        if (all.size > MAX_PHOTOS) all.take(all.size - MAX_PHOTOS).forEach { it.delete() }
        return added
    }

    private fun decode(context: Context, uri: Uri): Bitmap? {
        val cr = context.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) } ?: return null
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val opts = BitmapFactory.Options().apply { inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight) }
        var bmp = cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) } ?: return null
        val rotation = try {
            cr.openInputStream(uri)?.use { s ->
                when (android.media.ExifInterface(s).getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION, 1)) {
                    android.media.ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                    android.media.ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                    android.media.ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                    else -> 0f
                }
            } ?: 0f
        } catch (_: Exception) { 0f }
        val scale = minOf(1f, MAX_SIDE.toFloat() / maxOf(bmp.width, bmp.height))
        if (rotation != 0f || scale < 1f) {
            val m = Matrix().apply { postRotate(rotation); postScale(scale, scale) }
            val turned = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
            if (turned !== bmp) bmp.recycle()
            bmp = turned
        }
        return bmp
    }
}
