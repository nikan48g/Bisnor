package com.hnn.bisnor.util

import com.hnn.bisnor.util.Tr

import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.hnn.bisnor.R
import com.hnn.bisnor.data.remote.AuthManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Shared sign-in / sign-up dialog. Reused by Profile and Settings so account
 * handling lives in exactly one place.
 */
object AuthDialogHelper {

    fun show(
        context: Context,
        authManager: AuthManager,
        scope: CoroutineScope,
        onSuccess: () -> Unit
    ) {
        val dialogView = LayoutInflater.from(context).inflate(R.layout.dialog_auth, null)
        val tvTitle = dialogView.findViewById<TextView>(R.id.tv_auth_dialog_title)
        val layoutAvatarPicker = dialogView.findViewById<LinearLayout>(R.id.layout_avatar_picker)
        val avatarPreview = dialogView.findViewById<ImageView>(R.id.img_signup_avatar)
        val btnChooseAvatar = dialogView.findViewById<MaterialButton>(R.id.btn_signup_choose_avatar)
        val btnForgot = dialogView.findViewById<MaterialButton>(R.id.btn_auth_forgot)
        val tvAvatarName = dialogView.findViewById<TextView>(R.id.tv_signup_avatar_name)
        val etUser = dialogView.findViewById<TextInputEditText>(R.id.et_auth_username)
        val etPass = dialogView.findViewById<TextInputEditText>(R.id.et_auth_password)
        val btnSubmit = dialogView.findViewById<MaterialButton>(R.id.btn_auth_submit)
        val btnSwitch = dialogView.findViewById<MaterialButton>(R.id.btn_auth_switch_mode)

        var isRegisterMode = false
        val avatars = AuthManager.FUNNY_AVATARS
        var selectedAvatar = avatars.find { it.id == authManager.userAvatarId } ?: avatars.first()

        fun updateAvatarPreview() {
            avatarPreview.setImageResource(selectedAvatar.drawableRes)
            tvAvatarName.text = selectedAvatar.name
        }

        btnChooseAvatar.setOnClickListener {
            AvatarPickerDialogHelper.show(context, selectedAvatar.id) {
                selectedAvatar = it
                updateAvatarPreview()
            }
        }

        val useTotp = dialogView.findViewById<android.widget.CheckBox>(R.id.auth_enable_totp)
        btnForgot.setOnClickListener {
            AccountSecurityDialogs.recover(context, scope, etUser.text?.toString().orEmpty())
        }

        val dialog = MaterialAlertDialogBuilder(context).setView(dialogView).create()

        fun updateUi() {
            useTotp.visibility = if (isRegisterMode) View.VISIBLE else View.GONE
            btnForgot.visibility = if (isRegisterMode) View.GONE else View.VISIBLE
            if (isRegisterMode) {
                tvTitle.text = Tr.s(R.string.s_492ec9c)
                layoutAvatarPicker.visibility = View.VISIBLE
                updateAvatarPreview()
                btnSubmit.text = Tr.s(R.string.s_43af5ad)
                btnSwitch.text = Tr.s(R.string.s_ed9966c)
            } else {
                tvTitle.text = Tr.s(R.string.s_bc08f6a)
                layoutAvatarPicker.visibility = View.GONE
                btnSubmit.text = Tr.s(R.string.s_32a81e5)
                btnSwitch.text = Tr.s(R.string.s_83fe87f)
            }
        }

        btnSwitch.setOnClickListener {
            isRegisterMode = !isRegisterMode
            updateUi()
        }

        btnSubmit.setOnClickListener {
            val username = etUser.text?.toString()?.trim() ?: ""
            val password = etPass.text?.toString()?.trim() ?: ""
            if (username.isEmpty() || password.isEmpty()) {
                Toast.makeText(context, Tr.s(R.string.s_2699bfc), Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            scope.launch {
                btnSubmit.isEnabled = false
                btnSwitch.isEnabled = false
                btnChooseAvatar.isEnabled = false
                btnSubmit.text = Tr.s(R.string.s_0248469)
                val (success, message) = if (isRegisterMode) {
                    authManager.register(username, password, selectedAvatar.id)
                } else {
                    authManager.login(username, password) { AccountSecurityDialogs.requestTotp(context) }
                }
                btnSubmit.isEnabled = true
                btnSwitch.isEnabled = true
                btnChooseAvatar.isEnabled = true
                if (message.isNotBlank()) Toast.makeText(context, message, Toast.LENGTH_LONG).show()
                if (success) {
                    dialog.dismiss()
                    onSuccess()
                    if (isRegisterMode && useTotp.isChecked) AccountSecurityDialogs.setup(context, scope)
                } else {
                    updateUi()
                }
            }
        }

        updateUi()
        dialog.show()
    }
}
