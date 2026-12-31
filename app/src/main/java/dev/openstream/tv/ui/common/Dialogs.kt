package dev.openstream.tv.ui.common

import android.content.Context
import android.text.InputType
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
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
        searchAction: Boolean = false,
        onCancel: (() -> Unit)? = null,
        onOk: (String) -> Unit
    ) {
        val b = DialogInputBinding.inflate(LayoutInflater.from(context))
        b.input.hint = hint
        b.input.setText(text)
        b.input.setSingleLine(true)
        if (numeric) b.input.inputType = InputType.TYPE_CLASS_NUMBER
        if (password) b.input.inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
        b.input.imeOptions = (if (searchAction) EditorInfo.IME_ACTION_SEARCH else EditorInfo.IME_ACTION_DONE) or
            EditorInfo.IME_FLAG_NO_EXTRACT_UI
        b.input.setSelection(b.input.text?.length ?: 0)

        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        var submitted = false
        val dialog = MaterialAlertDialogBuilder(context)
            .setTitle(title)
            .setView(b.root)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.ok, null)
            .create()

        val submit = {
            if (!submitted) {
                submitted = true
                imm?.hideSoftInputFromWindow(b.input.windowToken, 0)
                val value = b.input.text?.toString().orEmpty()
                dialog.dismiss()
                onOk(value)
            }
        }

        b.input.setOnEditorActionListener { _, actionId, event ->
            val isAction = actionId == EditorInfo.IME_ACTION_SEARCH ||
                actionId == EditorInfo.IME_ACTION_DONE ||
                actionId == EditorInfo.IME_ACTION_GO ||
                actionId == EditorInfo.IME_ACTION_SEND
            val isEnter = event != null && event.action == KeyEvent.ACTION_DOWN &&
                (event.keyCode == KeyEvent.KEYCODE_ENTER || event.keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER)
            if (isAction || isEnter) {
                submit()
                true
            } else {
                false
            }
        }
        b.input.setOnKeyListener { _, keyCode, event ->
            if (event.action == KeyEvent.ACTION_DOWN &&
                (keyCode == KeyEvent.KEYCODE_ENTER || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER)
            ) {
                submit()
                true
            } else {
                false
            }
        }

        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
        dialog.setOnShowListener {
            dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE)?.setOnClickListener { submit() }
            b.input.requestFocus()
            b.input.post { imm?.showSoftInput(b.input, InputMethodManager.SHOW_IMPLICIT) }
        }
        if (onCancel != null) {
            dialog.setOnDismissListener {
                if (!submitted) onCancel()
            }
        }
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
