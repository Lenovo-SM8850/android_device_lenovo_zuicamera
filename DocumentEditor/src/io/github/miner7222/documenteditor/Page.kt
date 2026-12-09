// SPDX-License-Identifier: Apache-2.0

package io.github.miner7222.documenteditor

import android.content.Context
import android.net.Uri

// One scanned page: the camera's image and the clockwise rotation, in degrees, this app shows and
// exports it with. The image itself is never changed.
internal class Page(var uri: Uri, var rotation: Int)

// Keeps the page rotations while the camera has the pages, between "Add pages" and its return.
internal class RotationStore(context: Context) {
    private val preferences = context.getSharedPreferences("rotations", Context.MODE_PRIVATE)

    fun rotation(uri: Uri): Int {
        val rotation = preferences.getInt(uri.toString(), 0)
        return if (rotation == 90 || rotation == 180 || rotation == 270) rotation else 0
    }

    // Replaces the stored rotations with those of pages, which drops every other image.
    fun save(pages: List<Page>) {
        val editor = preferences.edit().clear()
        for (page in pages) {
            if (page.rotation != 0) editor.putInt(page.uri.toString(), page.rotation)
        }
        editor.apply()
    }

    fun clear() = preferences.edit().clear().apply()
}
