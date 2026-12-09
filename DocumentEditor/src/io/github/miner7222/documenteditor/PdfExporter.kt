// SPDX-License-Identifier: Apache-2.0

package io.github.miner7222.documenteditor

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.Executors

// Writes the pages as one PDF into Documents/Scans through MediaStore.
internal object PdfExporter {
    const val FOLDER = "Scans"
    const val EXTENSION = ".pdf"
    const val MIME_TYPE = "application/pdf"

    // A4 at 300 dpi.
    private const val MAX_LONG_EDGE = 2480
    private const val JPEG_QUALITY = 85

    class Result(val uri: Uri, val displayName: String)

    // name has no extension. onProgress gets the number of finished pages, on the calling thread.
    @Throws(IOException::class)
    fun export(context: Context, name: String, pages: List<Page>, onProgress: (Int) -> Unit): Result {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name + EXTENSION)
            put(MediaStore.MediaColumns.MIME_TYPE, MIME_TYPE)
            put(MediaStore.MediaColumns.RELATIVE_PATH,
                Environment.DIRECTORY_DOCUMENTS + "/" + FOLDER + "/")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val collection = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val uri = resolver.insert(collection, values) ?: throw IOException("No MediaStore row")
        try {
            val output = resolver.openOutputStream(uri, "w") ?: throw IOException("No stream")
            output.use {
                val writer = PdfWriter(it)
                val jpeg = ByteArrayOutputStream()
                pages.forEachIndexed { index, page ->
                    // One page at a time: the bitmap is recycled before the next one is decoded.
                    val bitmap = rotate(
                        PageImage.decodeScaled(resolver, page.uri, MAX_LONG_EDGE), page.rotation)
                    val width = bitmap.width
                    val height = bitmap.height
                    jpeg.reset()
                    val encoded = bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, jpeg)
                    bitmap.recycle()
                    if (!encoded) throw IOException("JPEG encoding failed")
                    writer.addPage(width, height, jpeg.size()) { stream -> jpeg.writeTo(stream) }
                    onProgress(index + 1)
                }
                writer.finish()
            }
            val published = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
            if (resolver.update(uri, published, null, null) != 1) throw IOException("Not published")
            return Result(uri, displayName(context, uri) ?: (name + EXTENSION))
        } catch (e: Throwable) {
            // Also on OutOfMemoryError, so that no pending row is left behind.
            try {
                resolver.delete(uri, null, null)
            } catch (ignored: Exception) {
                // The pending row expires on its own.
            }
            throw if (e is IOException) e else IOException(e)
        }
    }

    // Returns the bitmap rotated clockwise, and recycles the given one if a new one was made.
    private fun rotate(bitmap: Bitmap, degrees: Int): Bitmap {
        if (degrees % 360 == 0) return bitmap
        val matrix = Matrix().apply { postRotate(degrees.toFloat()) }
        val rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        if (rotated !== bitmap) bitmap.recycle()
        return rotated
    }

    // MediaStore renames the file if the name is taken, so the final name is read back.
    private fun displayName(context: Context, uri: Uri): String? = try {
        context.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME),
            null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
    } catch (e: Exception) {
        null
    }
}

// Keep image reads and PDF export alive across configuration changes.
internal class ExportModel : ViewModel() {
    sealed interface State
    object Idle : State
    object ReadingEdit : State
    class Edited(val original: Uri, val copy: Uri?) : State
    class Running(val done: Int, val total: Int) : State
    class Saved(val uri: Uri, val displayName: String) : State
    object Failed : State

    private val executor = Executors.newSingleThreadExecutor()
    private val mutableState = MutableLiveData<State>(Idle)
    val state: LiveData<State> get() = mutableState

    fun readEdit(
        context: Context,
        original: Uri,
        returned: Uri?,
        since: Long,
        editor: String?,
    ) {
        if (mutableState.value != Idle) return
        val resolver = context.applicationContext.contentResolver
        mutableState.value = ReadingEdit
        executor.execute {
            val candidate = returned ?: editor?.let {
                PageImage.editedCopy(resolver, since, original, it)
            }
            val copy = candidate?.takeIf { PageImage.isReadable(resolver, it) }
            mutableState.postValue(Edited(original, copy))
        }
    }

    fun export(context: Context, name: String, pages: List<Page>) {
        if (mutableState.value != Idle) return
        val application = context.applicationContext
        val total = pages.size
        mutableState.value = Running(0, total)
        executor.execute {
            val result = try {
                val saved = PdfExporter.export(application, name, pages) { done ->
                    if (done < total) mutableState.postValue(Running(done, total))
                }
                Saved(saved.uri, saved.displayName)
            } catch (e: Exception) {
                Failed
            }
            mutableState.postValue(result)
        }
    }

    // Called once the result has been shown and dismissed.
    fun reset() {
        if (mutableState.value !is Running && mutableState.value != ReadingEdit) {
            mutableState.value = Idle
        }
    }

    override fun onCleared() {
        executor.shutdown()
    }
}
