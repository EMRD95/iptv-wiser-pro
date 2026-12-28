package dev.openstream.tv.ui.common

import android.content.Context
import android.text.InputType
import android.view.LayoutInflater
import android.widget.Toast
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import dev.openstream.tv.R
import dev.openstream.tv.databinding.DialogInputBinding

object Dialogs {

    fun input(
        context: Context,
        title: String,
        hint: String = "",
        text: String = "",
        numeric: Boolean = false,
        password: Boolean = false,
        onOk: (String) -> Unit
    ) {
        val b = DialogInputBinding.inflate(LayoutInflater.from(context))
        b.input.hint = hint
        b.input.setText(text)
        if (numeric) b.input.inputType = InputType.TYPE_CLASS_NUMBER
        if (password) b.input.inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
        val dialog = MaterialAlertDialogBuilder(context)
            .setTitle(title)
            .setView(b.root)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.ok) { _, _ -> onOk(b.input.text.toString()) }
            .create()
        dialog.setOnShowListener { b.input.requestFocus() }
        dialog.show()
    }

    fun list(context: Context, title: String, items: List<String>, selected: Int = -1, onPick: (Int) -> Unit) {
        MaterialAlertDialogBuilder(context)
            .setTitle(title)
            .setSingleChoiceItems(items.toTypedArray(), selected) { dialog, which ->
                dialog.dismiss()
                onPick(which)
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    fun confirm(context: Context, title: String, message: String, positive: String, onOk: () -> Unit) {
        MaterialAlertDialogBuilder(context)
            .setTitle(title)
            .setMessage(message)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(positive) { _, _ -> onOk() }
            .show()
    }

    fun info(context: Context, title: String, message: String) {
        MaterialAlertDialogBuilder(context)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton(R.string.close, null)
            .show()
    }
}

object ToastHelper {
    fun show(context: Context, message: String) {
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
    }
}
