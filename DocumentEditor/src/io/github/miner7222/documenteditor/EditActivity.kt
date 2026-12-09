// SPDX-License-Identifier: Apache-2.0

package io.github.miner7222.documenteditor

import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ComponentName
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.view.ContextThemeWrapper
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.ActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.PopupMenu
import androidx.lifecycle.ViewModelProvider
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.SimpleItemAnimator
import com.android.settingslib.collapsingtoolbar.CollapsingToolbarBaseActivity
import com.google.android.material.floatingactionbutton.ExtendedFloatingActionButton
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.snackbar.Snackbar
import java.util.concurrent.Executors

// Shows the pages the camera scanned, lets the user reorder, rotate, edit and delete them, and
// saves them as one PDF. The camera forgets its pages while this is open: RESULT_OK hands them
// back to continue scanning, RESULT_CANCELED starts a new scan.
class EditActivity : CollapsingToolbarBaseActivity() {
    private val pages = ArrayList<Page>()
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    // Material components need a Material theme, which the Settings theme is not.
    private val materialContext by lazy {
        ContextThemeWrapper(this, R.style.Theme_DocumentEditor_Material)
    }
    private lateinit var rotations: RotationStore
    private lateinit var model: ExportModel
    private lateinit var root: ViewGroup
    private lateinit var recycler: RecyclerView
    private lateinit var adapter: PageAdapter
    private lateinit var saveButton: ExtendedFloatingActionButton
    private lateinit var loading: View

    private var loaded = false

    // The page that is open in an image editor.
    private var editingUri: Uri? = null
    private var editStartedAt = 0L
    private var editorPackage: String? = null
    private var progressDialog: AlertDialog? = null
    private var savedDialog: AlertDialog? = null

    // Learns which editor the user picked in the chooser.
    private val chosenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            editorPackage = intent.getParcelableExtra(Intent.EXTRA_CHOSEN_COMPONENT,
                ComponentName::class.java)?.packageName
        }
    }

    private val editLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()) { onEdited(it) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_edit)
        rotations = RotationStore(this)
        model = ViewModelProvider(this)[ExportModel::class.java]
        // The button goes beside the scrolling content, so the collapsing title does not move it.
        root = findViewById(com.android.settingslib.collapsingtoolbar.R.id.content_parent)
        layoutInflater.inflate(R.layout.save_button, root, true)
        saveButton = findViewById(R.id.save_pdf)
        saveButton.setOnClickListener { askFileName() }
        loading = findViewById(R.id.loading)

        adapter = PageAdapter(pages, PageListener())
        recycler = findViewById(R.id.pages)
        recycler.layoutManager = GridLayoutManager(this, columns())
        recycler.adapter = adapter
        // A thumbnail that arrives must not cross-fade its card.
        (recycler.itemAnimator as? SimpleItemAnimator)?.supportsChangeAnimations = false
        ItemTouchHelper(DragCallback()).attachToRecyclerView(recycler)

        supportFragmentManager.setFragmentResultListener(SaveDialogFragment.REQUEST, this) { _, result ->
            val name = result.getString(SaveDialogFragment.NAME)
            if (name != null && loaded) {
                model.export(this, name, pages.map { Page(it.uri, it.rotation) })
            }
        }
        model.state.observe(this) { render(it) }
        registerReceiver(chosenReceiver, IntentFilter(ACTION_EDITOR_CHOSEN), RECEIVER_NOT_EXPORTED)

        if (savedInstanceState == null || !restorePages(savedInstanceState)) loadPages()
    }

    private fun restorePages(state: Bundle): Boolean {
        val uris = state.getParcelableArrayList(STATE_URIS, Uri::class.java) ?: return false
        val saved = state.getIntArray(STATE_ROTATIONS) ?: return false
        if (uris.isEmpty() || saved.size != uris.size) return false
        uris.forEachIndexed { index, uri -> pages.add(Page(uri, saved[index])) }
        editingUri = state.getParcelable(STATE_EDITING, Uri::class.java)
        editStartedAt = state.getLong(STATE_EDIT_STARTED)
        editorPackage = state.getString(STATE_EDITOR)
        showPages()
        return true
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (!loaded) return
        outState.putParcelableArrayList(STATE_URIS, ArrayList(pages.map { it.uri }))
        outState.putIntArray(STATE_ROTATIONS, pages.map { it.rotation }.toIntArray())
        outState.putParcelable(STATE_EDITING, editingUri)
        outState.putLong(STATE_EDIT_STARTED, editStartedAt)
        outState.putString(STATE_EDITOR, editorPackage)
    }

    override fun onDestroy() {
        // The export state shows these again after a configuration change.
        progressDialog?.dismiss()
        savedDialog?.apply {
            setOnDismissListener(null)
            dismiss()
        }
        worker.shutdown()
        unregisterReceiver(chosenReceiver)
        super.onDestroy()
    }

    // Window width breakpoints: compact, medium, expanded, large.
    private fun columns(): Int {
        val width = resources.configuration.screenWidthDp
        return when {
            width < 600 -> 2
            width < 840 -> 3
            width < 1200 -> 4
            else -> 5
        }
    }

    // Reads the page list of a new session and drops the pages that cannot be opened.
    private fun loadPages() {
        val uris = ArrayList<Uri>()
        // Only the camera may hand over pages: this app reads them with its own media permission.
        if (callingActivity?.packageName == CAMERA_PACKAGE) {
            intent.clipData?.let { clip ->
                for (index in 0 until minOf(clip.itemCount, MAX_PAGES)) {
                    clip.getItemAt(index).uri
                        ?.takeIf { it.scheme == ContentResolver.SCHEME_CONTENT }
                        ?.let { uris.add(it) }
                }
            }
        }
        if (uris.isEmpty()) {
            close()
            return
        }
        loading.visibility = View.VISIBLE
        saveButton.visibility = View.GONE
        val resolver = applicationContext.contentResolver
        worker.execute {
            val readable = uris.filter { PageImage.isReadable(resolver, it) }
            main.post {
                if (isDestroyed) return@post
                val skipped = uris.size - readable.size
                if (readable.isEmpty()) {
                    Toast.makeText(this, unreadableText(skipped), Toast.LENGTH_LONG).show()
                    close()
                    return@post
                }
                readable.forEach { pages.add(Page(it, rotations.rotation(it))) }
                // Drops the rotations of earlier sessions.
                rotations.save(pages)
                showPages()
                if (skipped > 0) message(unreadableText(skipped)).show()
            }
        }
    }

    private fun unreadableText(count: Int) =
        resources.getQuantityString(R.plurals.pages_unreadable, count, count)

    private fun showPages() {
        loaded = true
        loading.visibility = View.GONE
        saveButton.visibility = View.VISIBLE
        adapter.loaded = true
        updateTitle()
    }

    private fun updateTitle() {
        title = resources.getQuantityString(R.plurals.page_count, pages.size, pages.size)
    }

    // Leaves without handing the pages back, so the camera starts a new scan.
    private fun close() {
        setResult(Activity.RESULT_CANCELED)
        finish()
    }

    private fun message(text: CharSequence): Snackbar =
        Snackbar.make(materialContext, root, text, Snackbar.LENGTH_LONG).setAnchorView(saveButton)

    // Page actions.

    private inner class PageListener : PageAdapter.Listener {
        override fun onPageClick(card: View, page: Page) = showActions(card, page)

        override fun onAddPages() = addPages()

        // The accessibility actions of a card move it by one place.
        override fun onPageMove(from: Int, to: Int) {
            adapter.move(from, to)
            adapter.renumber()
        }
    }

    private fun showActions(card: View, page: Page) {
        val popup = PopupMenu(materialContext, card)
        popup.menuInflater.inflate(R.menu.page_actions, popup.menu)
        popup.setForceShowIcon(true)
        popup.menu.findItem(R.id.edit).isEnabled = canEdit(page.uri)
        popup.setOnMenuItemClickListener { item ->
            val index = pages.indexOf(page)
            if (index >= 0) {
                when (item.itemId) {
                    R.id.rotate -> rotate(index)
                    R.id.edit -> edit(page)
                    R.id.delete -> delete(index)
                }
            }
            true
        }
        popup.show()
    }

    private fun rotate(index: Int) {
        val page = pages[index]
        page.rotation = (page.rotation + 90) % 360
        rotations.save(pages)
        // The visible card turns in place. A card that is bound later reads the new rotation.
        (recycler.findViewHolderForAdapterPosition(index) as? PageAdapter.PageHolder)
            ?.thumbnail?.setPageRotation(page.rotation, animate = true)
    }

    private fun delete(index: Int) {
        if (pages.size == 1) {
            close()
            return
        }
        val page = adapter.removeAt(index)
        rotations.save(pages)
        updateTitle()
        message(getString(R.string.page_deleted)).setAction(R.string.undo) {
            adapter.insert(minOf(index, pages.size), page)
            rotations.save(pages)
            updateTitle()
        }.show()
    }

    private fun addPages() {
        // The camera sends the pages back with the new ones, and the rotations wait in the store.
        rotations.save(pages)
        val uris = ArrayList(pages.map { it.uri })
        val result = Intent().putParcelableArrayListExtra(EXTRA_ORIGIN_URIS, uris)
        // Passes on read access to edited copies the camera did not create.
        result.clipData = ClipData.newRawUri(null, uris[0]).apply {
            uris.drop(1).forEach { addItem(ClipData.Item(it)) }
        }
        result.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        setResult(Activity.RESULT_OK, result)
        finish()
    }

    // Image editor.

    private fun editIntent(uri: Uri): Intent {
        var flags = Intent.FLAG_GRANT_READ_URI_PERMISSION
        // A write grant can only be passed on if the camera gave one. Asking for it without
        // holding it makes the system refuse to start the editor.
        if (checkUriPermission(uri, Process.myPid(), Process.myUid(),
                Intent.FLAG_GRANT_WRITE_URI_PERMISSION) == PackageManager.PERMISSION_GRANTED) {
            flags = flags or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        }
        return Intent(Intent.ACTION_EDIT).setDataAndType(uri, MIME_JPEG).addFlags(flags)
    }

    private fun canEdit(uri: Uri) = packageManager.queryIntentActivities(
        Intent(Intent.ACTION_EDIT).setDataAndType(uri, MIME_JPEG),
        PackageManager.MATCH_DEFAULT_ONLY).isNotEmpty()

    private fun edit(page: Page) {
        editingUri = page.uri
        editStartedAt = System.currentTimeMillis() / 1000
        editorPackage = null
        val chosen = PendingIntent.getBroadcast(this, 0,
            Intent(ACTION_EDITOR_CHOSEN).setPackage(packageName),
            PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        try {
            editLauncher.launch(Intent.createChooser(editIntent(page.uri), null, chosen.intentSender))
        } catch (e: RuntimeException) {
            // No editor, or the grant was refused.
            editingUri = null
        }
    }

    private fun onEdited(result: ActivityResult) {
        val original = editingUri ?: return
        editingUri = null
        val page = pages.firstOrNull { it.uri == original } ?: return
        // An editor with a write grant may have changed the image in place.
        Thumbnails.evict(original)
        val index = pages.indexOf(page)
        if (result.resultCode != Activity.RESULT_OK) {
            adapter.notifyItemChanged(index)
            return
        }
        // MediaStore may name the original under another volume (external, external_primary).
        val returned = result.data?.data?.takeIf {
            it.scheme == ContentResolver.SCHEME_CONTENT && it != original &&
                !(it.authority == original.authority && it.lastPathSegment == original.lastPathSegment)
        }
        model.readEdit(applicationContext, original, returned, editStartedAt, editorPackage)
    }

    private fun applyEdit(result: ExportModel.Edited) {
        val index = pages.indexOfFirst { it.uri == result.original }
        if (index >= 0) {
            Thumbnails.evict(result.original)
            if (result.copy != null) {
                pages[index].uri = result.copy
                rotations.save(pages)
            }
            adapter.notifyItemChanged(index)
        }
        recycler.visibility = View.VISIBLE
        loading.visibility = View.GONE
        saveButton.visibility = View.VISIBLE
        model.reset()
    }

    // Saving.

    private fun askFileName() {
        val fragments = supportFragmentManager
        if (!loaded || fragments.isStateSaved || fragments.findFragmentByTag(SaveDialogFragment.TAG) != null) {
            return
        }
        SaveDialogFragment().show(fragments, SaveDialogFragment.TAG)
    }

    private fun render(state: ExportModel.State) {
        when (state) {
            ExportModel.ReadingEdit -> {
                recycler.visibility = View.INVISIBLE
                saveButton.visibility = View.GONE
                loading.visibility = View.VISIBLE
            }
            is ExportModel.Edited -> applyEdit(state)
            is ExportModel.Running -> showProgress(state)
            is ExportModel.Saved -> {
                hideProgress()
                // The saved document ends the need to remember rotations for the camera.
                rotations.clear()
                if (savedDialog == null) showSaved(state)
            }
            is ExportModel.Failed -> {
                hideProgress()
                message(getString(R.string.save_failed)).show()
                model.reset()
            }
            else -> hideProgress()
        }
    }

    private fun showProgress(state: ExportModel.Running) {
        val dialog = progressDialog ?: AlertDialog.Builder(this)
            .setTitle(R.string.saving)
            .setView(R.layout.dialog_progress)
            .setCancelable(false)
            .create()
            .also {
                it.show()
                progressDialog = it
            }
        dialog.findViewById<LinearProgressIndicator>(R.id.progress)?.apply {
            max = state.total
            setProgressCompat(state.done, true)
        }
        dialog.findViewById<TextView>(R.id.progress_text)?.text = getString(
            R.string.saving_progress, minOf(state.done + 1, state.total), state.total)
    }

    private fun hideProgress() {
        progressDialog?.dismiss()
        progressDialog = null
    }

    // Open and Share keep the dialog, so both stay available until the user is done.
    private fun showSaved(state: ExportModel.Saved) {
        val path = Environment.DIRECTORY_DOCUMENTS + "/" + PdfExporter.FOLDER + "/" + state.displayName
        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.pdf_saved)
            .setMessage(path)
            .setPositiveButton(R.string.open, null)
            .setNegativeButton(R.string.share, null)
            .setNeutralButton(R.string.done, null)
            .create()
        dialog.setOnDismissListener {
            savedDialog = null
            model.reset()
        }
        dialog.show()
        savedDialog = dialog
        val view = Intent(Intent.ACTION_VIEW)
            .setDataAndType(state.uri, PdfExporter.MIME_TYPE)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).apply {
            isEnabled = packageManager.queryIntentActivities(
                view, PackageManager.MATCH_DEFAULT_ONLY).isNotEmpty()
            setOnClickListener { startExternal(view) }
        }
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener {
            val send = Intent(Intent.ACTION_SEND)
                .setType(PdfExporter.MIME_TYPE)
                .putExtra(Intent.EXTRA_STREAM, state.uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            // The grant follows the clip data through the chooser.
            send.clipData = ClipData.newRawUri(null, state.uri)
            startExternal(Intent.createChooser(send, null))
        }
    }

    private fun startExternal(intent: Intent) {
        try {
            startActivity(intent)
        } catch (e: RuntimeException) {
            // The app that handled this was removed or disabled.
        }
    }

    // Reordering by drag: long-press a page card, then move it over another page.
    private inner class DragCallback : ItemTouchHelper.Callback() {
        private var moved = false

        override fun getMovementFlags(list: RecyclerView, holder: RecyclerView.ViewHolder): Int {
            if (holder !is PageAdapter.PageHolder || pages.size < 2) return 0
            return makeMovementFlags(ItemTouchHelper.UP or ItemTouchHelper.DOWN or
                ItemTouchHelper.START or ItemTouchHelper.END, 0)
        }

        override fun canDropOver(
            list: RecyclerView,
            current: RecyclerView.ViewHolder,
            target: RecyclerView.ViewHolder,
        ) = target is PageAdapter.PageHolder

        override fun onMove(
            list: RecyclerView,
            holder: RecyclerView.ViewHolder,
            target: RecyclerView.ViewHolder,
        ): Boolean {
            val from = holder.bindingAdapterPosition
            val to = target.bindingAdapterPosition
            if (from == RecyclerView.NO_POSITION || to == RecyclerView.NO_POSITION ||
                from >= pages.size || to >= pages.size) {
                return false
            }
            adapter.move(from, to)
            moved = true
            // The visible cards show their new numbers while the drag goes on.
            for (index in 0 until list.childCount) {
                val child = list.getChildViewHolder(list.getChildAt(index))
                val position = child.bindingAdapterPosition
                if (child is PageAdapter.PageHolder && position != RecyclerView.NO_POSITION) {
                    child.setNumber(position + 1)
                }
            }
            list.performHapticFeedback(HapticFeedbackConstants.SEGMENT_FREQUENT_TICK)
            return true
        }

        override fun onSelectedChanged(holder: RecyclerView.ViewHolder?, actionState: Int) {
            super.onSelectedChanged(holder, actionState)
            if (actionState == ItemTouchHelper.ACTION_STATE_DRAG && holder is PageAdapter.PageHolder) {
                moved = false
                holder.setLifted(true, animate = true)
                holder.itemView.performHapticFeedback(HapticFeedbackConstants.DRAG_START)
            }
        }

        override fun clearView(list: RecyclerView, holder: RecyclerView.ViewHolder) {
            super.clearView(list, holder)
            // This also runs for cards that were not dragged.
            if (holder is PageAdapter.PageHolder && holder.itemView.isActivated) {
                holder.setLifted(false, animate = true)
                holder.itemView.performHapticFeedback(HapticFeedbackConstants.GESTURE_END)
            }
            if (!moved) return
            moved = false
            // Not during the layout pass that may have called this.
            list.post { if (!isDestroyed) adapter.renumber() }
        }

        override fun onSwiped(holder: RecyclerView.ViewHolder, direction: Int) {}

        override fun isItemViewSwipeEnabled() = false
    }

    private companion object {
        const val EXTRA_ORIGIN_URIS = "origin_uris"
        const val MIME_JPEG = "image/jpeg"
        const val STATE_URIS = "uris"
        const val STATE_ROTATIONS = "rotations"
        const val STATE_EDITING = "editing"
        const val STATE_EDIT_STARTED = "edit_started"
        const val STATE_EDITOR = "editor"
        const val ACTION_EDITOR_CHOSEN = "io.github.miner7222.documenteditor.action.EDITOR_CHOSEN"
        const val CAMERA_PACKAGE = "com.zui.camera"
        const val MAX_PAGES = 20
    }
}
