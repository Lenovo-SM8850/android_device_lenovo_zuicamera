// SPDX-License-Identifier: Apache-2.0

package io.github.miner7222.documenteditor

import android.content.ContentResolver
import android.content.ContentUris
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.LruCache
import java.io.IOException
import java.util.concurrent.Executors

// Decodes page images. ImageDecoder applies the EXIF orientation, so every bitmap is upright.
internal object PageImage {
    fun isReadable(resolver: ContentResolver, uri: Uri): Boolean = try {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
        options.outWidth > 0 && options.outHeight > 0
    } catch (e: Exception) {
        false
    }

    // MediaStore hides some owners. Only the chosen editor can supply a fallback copy.
    fun editedCopy(resolver: ContentResolver, sinceSeconds: Long, original: Uri, editor: String): Uri? = try {
        val collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        val originalId = try { ContentUris.parseId(original) } catch (e: Exception) { -1L }
        var found: Uri? = null
        resolver.query(collection,
            arrayOf(MediaStore.Images.Media._ID, MediaStore.Images.Media.OWNER_PACKAGE_NAME),
            "${MediaStore.Images.Media.DATE_ADDED} >= ? AND ${MediaStore.Images.Media._ID} != ?",
            arrayOf(sinceSeconds.toString(), originalId.toString()), null)?.use {
            while (it.moveToNext()) {
                if (it.getString(1) != editor) continue
                if (found != null) return@use null
                found = ContentUris.withAppendedId(collection, it.getLong(0))
            }
            found
        }
    } catch (e: Exception) {
        null
    }

    // For display: subsampled by a power of two while the long edge stays at least minLongEdge.
    @Throws(IOException::class)
    fun decodeSampled(resolver: ContentResolver, uri: Uri, minLongEdge: Int): Bitmap =
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, info, _ ->
            val longEdge = maxOf(info.size.width, info.size.height)
            var sample = 1
            while (longEdge / (sample * 2) >= minLongEdge) sample *= 2
            decoder.setTargetSampleSize(sample)
        }

    // For export: a software sRGB bitmap scaled down so that its long edge is at most maxLongEdge.
    // A smaller image keeps its size.
    @Throws(IOException::class)
    fun decodeScaled(resolver: ContentResolver, uri: Uri, maxLongEdge: Int): Bitmap =
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, info, _ ->
            val width = info.size.width
            val height = info.size.height
            val longEdge = maxOf(width, height)
            if (longEdge > maxLongEdge) {
                val scale = maxLongEdge.toFloat() / longEdge
                decoder.setTargetSize(maxOf(Math.round(width * scale), 1),
                    maxOf(Math.round(height * scale), 1))
            }
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            // The PDF declares DeviceRGB, so wide-gamut camera images are converted here.
            decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
        }.also {
            // With a gain map the encoder would append a second image to every page.
            it.gainmap = null
        }
}

// Thumbnails decoded off the main thread and kept across configuration changes.
internal object Thumbnails {
    private class Entry(val bitmap: Bitmap, val longEdge: Int)

    private const val CACHE_ENTRIES = 32

    private val cache = LruCache<Uri, Entry>(CACHE_ENTRIES)
    private val executor = Executors.newFixedThreadPool(2)
    private val main = Handler(Looper.getMainLooper())

    // The cached thumbnail if it was decoded for at least longEdge pixels.
    fun cached(uri: Uri, longEdge: Int): Bitmap? =
        cache.get(uri)?.takeIf { it.longEdge >= longEdge }?.bitmap

    // Calls back on the main thread, with null if the image cannot be decoded.
    fun load(resolver: ContentResolver, uri: Uri, longEdge: Int, callback: (Bitmap?) -> Unit) {
        executor.execute {
            val bitmap = try {
                PageImage.decodeSampled(resolver, uri, longEdge)
            } catch (e: Exception) {
                null
            }
            main.post {
                if (bitmap != null) cache.put(uri, Entry(bitmap, longEdge))
                callback(bitmap)
            }
        }
    }

    fun evict(uri: Uri) {
        cache.remove(uri)
    }
}
