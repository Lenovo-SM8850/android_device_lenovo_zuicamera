// SPDX-License-Identifier: Apache-2.0

package io.github.miner7222.documenteditor

import android.app.Dialog
import android.content.DialogInterface
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.DialogFragment
import com.google.android.material.textfield.TextInputLayout
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// Asks for the PDF file name and returns it, without extension, as a fragment result.
class SaveDialogFragment : DialogFragment() {
    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val builder = AlertDialog.Builder(requireContext())
        val content = LayoutInflater.from(builder.context).inflate(R.layout.dialog_save, null)
        val layout = content.findViewById<TextInputLayout>(R.id.file_name_layout)
        val input = content.findViewById<EditText>(R.id.file_name)
        // A restored dialog restores the text the user typed.
        if (savedInstanceState == null) {
            input.setText(defaultName())
            input.selectAll()
        }
        val dialog = builder
            .setTitle(R.string.save_pdf)
            .setView(content)
            .setPositiveButton(R.string.save, null)
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        dialog.window?.setSoftInputMode(
            WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE or
                WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        // The buttons exist once the dialog is shown. Save has its own listener so that an
        // invalid name keeps the dialog open.
        dialog.setOnShowListener {
            val save = dialog.getButton(DialogInterface.BUTTON_POSITIVE)
            fun validate() {
                val error = errorFor(nameOf(input))
                layout.error = error?.let { getString(it) }
                save.isEnabled = error == null
            }
            validate()
            input.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) = validate()
            })
            save.setOnClickListener {
                val name = nameOf(input)
                if (errorFor(name) != null) return@setOnClickListener
                parentFragmentManager.setFragmentResult(REQUEST,
                    Bundle().apply { putString(NAME, name) })
                dismiss()
            }
            input.setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_DONE) {
                    if (save.isEnabled) save.performClick()
                    true
                } else {
                    false
                }
            }
            input.requestFocus()
        }
        return dialog
    }

    // The typed name without surrounding spaces and without a typed ".pdf".
    private fun nameOf(input: EditText): String {
        val text = input.text.toString().trim()
        return if (text.endsWith(PdfExporter.EXTENSION, ignoreCase = true)) {
            text.dropLast(PdfExporter.EXTENSION.length).trim()
        } else {
            text
        }
    }

    private fun errorFor(name: String): Int? = when {
        name.isEmpty() -> R.string.file_name_empty
        name.contains('/') -> R.string.file_name_slash
        else -> null
    }

    // Digits stay ASCII in every locale.
    private fun defaultName() =
        "Scan_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.ROOT).format(Date())

    companion object {
        const val TAG = "save"
        const val REQUEST = "save"
        const val NAME = "name"
    }
}
