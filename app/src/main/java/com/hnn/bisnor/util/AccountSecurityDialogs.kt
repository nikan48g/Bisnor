package com.hnn.bisnor.util

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.text.InputType
import android.view.Gravity
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.hnn.bisnor.R
import com.hnn.bisnor.data.remote.SupabaseManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

object AccountSecurityDialogs {
    suspend fun requestTotp(context: Context, enrollment: SupabaseManager.TotpEnrollment? = null): String? {
        val qr = withContext(Dispatchers.Default) {
            enrollment?.uri?.takeIf { it.startsWith("otpauth://totp/") }?.let { QrCodeHelper.generateQrCode(it, 320) }
        }
        return withContext(Dispatchers.Main) {
            suspendCancellableCoroutine { continuation ->
                val field = TextInputEditText(context).apply {
                    setHint(R.string.auth_totp_code)
                    inputType = InputType.TYPE_CLASS_NUMBER
                    isSingleLine = true
                }
                val dialog = MaterialAlertDialogBuilder(context)
                    .setTitle(R.string.auth_totp_setup)
                    .setView(ScrollView(context).apply {
                        addView(form(context).apply {
                            if (enrollment != null) {
                                if (qr != null) addView(ImageView(context).apply {
                                    val size = (168 * resources.displayMetrics.density).toInt()
                                    layoutParams = LinearLayout.LayoutParams(size, size).apply { gravity = Gravity.CENTER_HORIZONTAL }
                                    setImageBitmap(qr)
                                    contentDescription = context.getString(R.string.auth_totp_qr)
                                })
                                addView(TextView(context).apply {
                                    text = context.getString(R.string.auth_totp_key, enrollment.secret)
                                    setTextIsSelectable(true)
                                })
                                addView(MaterialButton(context).apply {
                                    setText(R.string.auth_totp_copy)
                                    setOnClickListener {
                                        val clipboard = context.getSystemService(ClipboardManager::class.java)
                                        val clip = ClipData.newPlainText(context.getString(R.string.auth_totp_copy), enrollment.secret)
                                        clip.description.extras = android.os.PersistableBundle().apply {
                                            putBoolean("android.content.extra.IS_SENSITIVE", true)
                                        }
                                        clipboard.setPrimaryClip(clip)
                                        Toast.makeText(context, R.string.auth_totp_copied, Toast.LENGTH_SHORT).show()
                                    }
                                })
                            }
                            addView(field)
                        })
                    })
                    .setPositiveButton(android.R.string.ok, null)
                    .setNegativeButton(android.R.string.cancel, null)
                    .create()
                dialog.setOnDismissListener { if (continuation.isActive) continuation.resume(null) }
                dialog.show()
                dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                    val code = field.text?.toString().orEmpty()
                    if (!code.matches(Regex("[0-9]{6}"))) {
                        field.error = context.getString(R.string.auth_totp_code)
                    } else {
                        if (continuation.isActive) continuation.resume(code)
                        dialog.dismiss()
                    }
                }
                continuation.invokeOnCancellation { field.post { dialog.dismiss() } }
            }
        }

    }

    fun setup(context: Context, scope: CoroutineScope) = scope.launch {
        when (val result = SupabaseManager.setupTotpAndIssueCodes(context) { requestTotp(context, it) }) {
            SupabaseManager.TotpSetupResult.Cancelled -> Unit
            is SupabaseManager.TotpSetupResult.Failure ->
                Toast.makeText(context, result.messageRes, Toast.LENGTH_LONG).show()
            is SupabaseManager.TotpSetupResult.Success ->
                MaterialAlertDialogBuilder(context)
                    .setTitle(R.string.auth_recovery_codes)
                    .setView(form(context).apply {
                        addView(TextView(context).apply {
                            text = context.getString(R.string.auth_recovery_store) + "\n\n" + result.codes.joinToString("\n")
                            setTextIsSelectable(true)
                        })
                    })
                    .setPositiveButton(android.R.string.ok, null).show()
        }
    }

    fun recover(context: Context, scope: CoroutineScope, username: String) {
        val user = TextInputEditText(context).apply {
            setHint(R.string.s_b8a9ec7)
            setText(username)
            isSingleLine = true
        }
        val code = TextInputEditText(context).apply {
            setHint(R.string.auth_recovery_code)
            isSingleLine = true
        }
        val password = TextInputEditText(context).apply {
            setHint(R.string.auth_new_password)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            isSingleLine = true
        }
        val dialog = MaterialAlertDialogBuilder(context)
            .setTitle(R.string.auth_forgot_password)
            .setView(form(context).apply { addView(user); addView(code); addView(password) })
            .setPositiveButton(android.R.string.ok, null)
            .setNegativeButton(android.R.string.cancel, null).create()
        dialog.show()
        val submit = dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE)
        submit.setOnClickListener {
            submit.isEnabled = false
            scope.launch {
                val ok = SupabaseManager.recoverPassword(context, user.text.toString(), code.text.toString(), password.text.toString())
                Toast.makeText(context, if (ok) R.string.auth_recovery_done else R.string.auth_recovery_failed, Toast.LENGTH_LONG).show()
                if (ok) dialog.dismiss() else submit.isEnabled = true
            }
        }
    }

    private fun form(context: Context) = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        val inset = (24 * resources.displayMetrics.density).toInt()
        setPadding(inset, 0, inset, inset / 2)
    }
}
