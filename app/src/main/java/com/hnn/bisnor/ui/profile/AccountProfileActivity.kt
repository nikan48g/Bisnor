package com.hnn.bisnor.ui.profile

import com.hnn.bisnor.util.Tr

import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import coil.load
import coil.transform.CircleCropTransformation
import com.google.android.material.chip.Chip
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.hnn.bisnor.R
import com.hnn.bisnor.data.database.SmartTasteDatabase
import com.hnn.bisnor.data.remote.AuthManager
import com.hnn.bisnor.databinding.ActivityAccountProfileBinding
import com.hnn.bisnor.util.ThemeHelper
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class AccountProfileActivity : AppCompatActivity() {

    private lateinit var binding: ActivityAccountProfileBinding
    private lateinit var authManager: AuthManager
    private lateinit var tasteDb: SmartTasteDatabase

    override fun onCreate(savedInstanceState: Bundle?) {
        ThemeHelper.applyTheme(this)
        super.onCreate(savedInstanceState)
        binding = ActivityAccountProfileBinding.inflate(layoutInflater)
        setContentView(binding.root)

        authManager = AuthManager(this)
        tasteDb = SmartTasteDatabase(this)

        binding.toolbarProfile.setNavigationOnClickListener {
            finish()
        }

        setupProfileData()
        setupContentPreference()
        setupFavoriteGenres()

        binding.btnSaveProfile.setOnClickListener {
            val newName = binding.etUsername.text?.toString()?.trim() ?: ""
            if (newName.isNotEmpty()) {
                authManager.updateUsername(newName)
                binding.tvProfileName.text = newName
                Toast.makeText(this, Tr.s(R.string.s_fdd5fe2), Toast.LENGTH_SHORT).show()
            }
        }

        binding.btnChangeAvatarRound.setOnClickListener {
            showAvatarSelectionDialog()
        }
        binding.imgProfileAvatarLarge.setOnClickListener {
            showAvatarSelectionDialog()
        }

        binding.btnAccountSecurity.setOnClickListener {
            binding.btnAccountSecurity.isEnabled = false
            lifecycleScope.launch {
                try {
                    com.hnn.bisnor.util.AccountSecurityDialogs.setup(this@AccountProfileActivity, this).join()
                } finally {
                    binding.btnAccountSecurity.isEnabled = true
                }
            }
        }
        binding.btnAccountSecurity.visibility = if (authManager.isLoggedIn) View.VISIBLE else View.GONE

        binding.btnProfileLogoutFull.setOnClickListener {
            MaterialAlertDialogBuilder(this)
                .setTitle(Tr.s(R.string.s_e75c397))
                .setMessage(Tr.s(R.string.s_d8a775b))
                .setPositiveButton(Tr.s(R.string.s_6080666)) { _, _ ->
                    authManager.logout()
                    Toast.makeText(this, Tr.s(R.string.s_2442c7d), Toast.LENGTH_SHORT).show()
                    finish()
                }
                .setNegativeButton(Tr.s(R.string.s_c8d2a1f), null)
                .show()
        }
    }

    private fun setupProfileData() {
        val username = authManager.currentUsername.ifEmpty { Tr.s(R.string.s_5e61cd2) }
        binding.tvProfileName.text = username
        binding.etUsername.setText(username)

        val avatarUrl = authManager.userAvatarUrl
        if (avatarUrl.isNotEmpty()) {
            binding.imgProfileAvatarLarge.load(avatarUrl) {
                crossfade(true)
                transformations(CircleCropTransformation())
                placeholder(R.drawable.ic_account_circle)
                error(R.drawable.ic_account_circle)
            }
        } else {
            binding.imgProfileAvatarLarge.setImageResource(AuthManager.getAvatarDrawable(authManager.userAvatarId))
        }
    }

    private fun setupFavoriteGenres() {
        val savedFavorites = tasteDb.getFavoriteGenres()
        binding.chipGroupGenres.removeAllViews()

        for (genre in SmartTasteDatabase.DEFAULT_GENRES) {
            val chip = Chip(this).apply {
                text = genre
                isCheckable = true
                isChecked = savedFavorites.contains(genre)
                setOnCheckedChangeListener { _, isChecked ->
                    tasteDb.setFavoriteGenre(genre, isChecked)
                }
            }
            binding.chipGroupGenres.addView(chip)
        }
    }

    private fun setupContentPreference() {
        val currentPref = tasteDb.getContentTypePreference()
        when (currentPref) {
            "movie" -> binding.toggleGroupContentPref.check(R.id.btn_pref_movies)
            "series" -> binding.toggleGroupContentPref.check(R.id.btn_pref_series)
            else -> binding.toggleGroupContentPref.check(R.id.btn_pref_both)
        }

        binding.toggleGroupContentPref.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (isChecked) {
                val newPref = when (checkedId) {
                    R.id.btn_pref_movies -> "movie"
                    R.id.btn_pref_series -> "series"
                    else -> "all"
                }
                tasteDb.setContentTypePreference(newPref)
                val msg = when (newPref) {
                    "movie" -> Tr.s(R.string.s_8c8e71b)
                    "series" -> Tr.s(R.string.s_408c2b0)
                    else -> Tr.s(R.string.s_96a2638)
                }
                Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun showAvatarSelectionDialog() {
        com.hnn.bisnor.util.AvatarPickerDialogHelper.show(this, authManager) { avatar ->
            binding.imgProfileAvatarLarge.setImageResource(avatar.drawableRes)
            Toast.makeText(this, Tr.s(R.string.s_ae2ea53, avatar.name), Toast.LENGTH_SHORT).show()
        }
    }
}
