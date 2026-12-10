package com.hnn.bisnor.data.remote

import com.hnn.bisnor.util.Tr

import android.content.Context
import android.content.SharedPreferences
import android.util.Base64
import com.hnn.bisnor.BuildConfig
import com.hnn.bisnor.R
import com.hnn.bisnor.data.repository.FavoritesManager
import com.hnn.bisnor.data.repository.PlaylistsManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

data class FunnyAvatar(val id: String, val name: String, val drawableRes: Int)

class AuthManager(private val context: Context) {
    private val prefs: SharedPreferences = context.getSharedPreferences("bisnor_auth_v3", Context.MODE_PRIVATE)

    companion object {
        val FUNNY_AVATARS = listOf(
            FunnyAvatar("avatar_breakingbad", Tr.s(R.string.s_73a8530), R.drawable.avatar_breakingbad),
            FunnyAvatar("avatar_luffy", Tr.s(R.string.s_6cccc91), R.drawable.avatar_luffy),
            FunnyAvatar("avatar_wednesday", Tr.s(R.string.s_0bf7564), R.drawable.avatar_wednesday),
            FunnyAvatar("avatar_nami", Tr.s(R.string.s_53ffda0), R.drawable.avatar_nami),
            FunnyAvatar("avatar_garfield", Tr.s(R.string.s_823f1a0), R.drawable.avatar_garfield),
            FunnyAvatar("avatar_bluey", Tr.s(R.string.s_7aa4715), R.drawable.avatar_bluey),
            FunnyAvatar("avatar_bingo", Tr.s(R.string.s_ba75c7a), R.drawable.avatar_bingo),
            FunnyAvatar("avatar_carmen", Tr.s(R.string.s_6e02496), R.drawable.avatar_carmen),
            FunnyAvatar("avatar_film", Tr.s(R.string.s_40b3a80), R.drawable.avatar_film),
            FunnyAvatar("avatar_theater", Tr.s(R.string.s_00207f9), R.drawable.avatar_theater),
            FunnyAvatar("avatar_star", Tr.s(R.string.s_907623d), R.drawable.avatar_star)
        )

        fun getAvatarDrawable(id: String): Int {
            return FUNNY_AVATARS.find { it.id == id }?.drawableRes ?: R.drawable.avatar_breakingbad
        }
    }

    var currentUsername: String
        get() = prefs.getString("name", "") ?: ""
        private set(v) { prefs.edit().putString("name", v).apply() }

    var userAvatarId: String
        get() = prefs.getString("avatar", "avatar_breakingbad") ?: "avatar_breakingbad"
        set(v) { prefs.edit().putString("avatar", v).apply() }

    var userAvatarUrl: String
        get() = prefs.getString("url", "") ?: ""
        set(v) { prefs.edit().putString("url", v).apply() }

    val isLoggedIn: Boolean
        get() = currentUsername.isNotEmpty() && SupabaseManager.hasSession(context)

    var lastSyncTime: Long
        get() = prefs.getLong("sync", 0L)
        set(v) { prefs.edit().putLong("sync", v).apply() }

    fun updateUsername(v: String) { currentUsername = v }
    fun updateAvatarUrl(v: String) { userAvatarUrl = v }

    fun logout() {
        SupabaseManager.clearSession(context)
        currentUsername = ""
        userAvatarUrl = ""
        userAvatarId = "avatar_breakingbad"
        prefs.edit().clear().apply()
    }

    suspend fun register(username: String, password: String, avatarId: String = userAvatarId): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val cleanUser = username.trim().lowercase()
        val cleanPass = password.trim()

        if (!cleanUser.matches(Regex("^[a-z0-9_.-]{3,32}$"))) {
            return@withContext Pair(false, Tr.s(R.string.s_037bfd7))
        }
        if (cleanPass.length < 6) {
            return@withContext Pair(false, Tr.s(R.string.s_6c62242))
        }

        val (ok, message) = SupabaseManager.signUp(context, cleanUser, cleanPass, avatarId)
        if (ok) {
            userAvatarId = avatarId
            currentUsername = cleanUser
            if (SupabaseManager.claimLegacyAccount(context, cleanUser, cleanPass)) {
                SupabaseManager.fetchProfile(context)?.let { mergeCloudIntoLocal(context, it) }
            }
            syncUp(context)
            Pair(true, Tr.s(R.string.s_e512675))
        } else {
            Pair(false, message)
        }
    }

    suspend fun login(username: String, password: String, askTotp: suspend () -> String?): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val cleanUser = username.trim().lowercase()
        val cleanPass = password.trim()

        if (cleanUser.isEmpty() || cleanPass.isEmpty()) {
            return@withContext Pair(false, Tr.s(R.string.s_22a2d66))
        }

        val (ok, message) = SupabaseManager.signIn(context, cleanUser, cleanPass, askTotp)
        if (!ok) {
            return@withContext Pair(false, message)
        }

        currentUsername = cleanUser
        val profile = SupabaseManager.fetchProfile(context)
        if (profile != null) {
            val avatar = profile.optString("avatar_id", "avatar_breakingbad")
            if (avatar.isNotEmpty()) {
                userAvatarId = avatar
            }
            // Union instead of replace: watchlists saved offline (or on another
            // device) must never be wiped by a partly-populated cloud row.
            mergeCloudIntoLocal(context, profile)
        }
        // Push the union right away so the cloud copy self-heals when the old
        // client never managed to upload its favorites.
        syncUp(context)

        Pair(true, Tr.s(R.string.s_6911e7f))
    }

    private fun mergeCloudIntoLocal(c: Context, record: JSONObject) {
        val favManager = FavoritesManager(c)
        decompress(record.optString("favorites_data", ""))?.let { remote ->
            favManager.setFavoritesFromRawJson(mergeById(remote, favManager.getFavoritesRawJson()))
        }
        val playlistsManager = PlaylistsManager(c)
        decompress(record.optString("playlists_data", ""))?.let { remote ->
            playlistsManager.setPlaylistsFromRawJson(mergeById(remote, playlistsManager.getPlaylistsRawJson()))
        }
    }

    private fun decompress(value: String): String? {
        if (value.isBlank()) return null
        return runCatching { SupabaseManager.decompressString(value) }
            .getOrNull()?.takeIf { it.isNotBlank() && it != "[]" }
    }

    private fun mergeById(remoteJson: String, localJson: String): String {
        val merged = LinkedHashMap<String, JSONObject>()
        fun absorb(raw: String) {
            if (raw.isBlank()) return
            runCatching {
                val array = JSONArray(raw)
                for (i in 0 until array.length()) {
                    val obj = array.optJSONObject(i) ?: continue
                    val key = obj.optString("id").ifBlank { "index_${i}" }
                    merged[key] = obj
                }
            }
        }
        absorb(remoteJson)
        // Local entries overwrite remote ones for the same id: the device copy
        // is the most recent edit when the same item exists on both sides.
        absorb(localJson)
        return JSONArray(merged.values.toList()).toString()
    }

    suspend fun updateAvatar(newAvatarId: String): Boolean = withContext(Dispatchers.IO) {
        userAvatarId = newAvatarId
        if (!isLoggedIn) return@withContext true
        val payload = JSONObject().apply {
            put("avatar_id", newAvatarId)
        }
        SupabaseManager.patchProfile(context, payload)
    }

    /** Pull the other device's favorites/playlists on app start and push the union back. */
    // shortcut: union merge, so an item removed on another device comes back; upgrade with per-item tombstones.
    suspend fun refreshFromCloud(c: Context) = withContext(Dispatchers.IO) {
        if (!isLoggedIn) return@withContext
        SupabaseManager.fetchProfile(c)?.let { mergeCloudIntoLocal(c, it); syncUp(c) }
    }

    suspend fun syncUp(c: Context): Boolean = withContext(Dispatchers.IO) {
        if (!isLoggedIn) return@withContext false

        val favs = FavoritesManager(c).getFavoritesRawJson()
        val pls = PlaylistsManager(c).getPlaylistsRawJson()

        val payload = JSONObject().apply {
            put("favorites_data", SupabaseManager.compressString(favs))
            put("playlists_data", SupabaseManager.compressString(pls))
            put("avatar_id", userAvatarId)
        }

        val ok = SupabaseManager.patchProfile(c, payload)
        if (ok) lastSyncTime = System.currentTimeMillis()
        ok
    }

    suspend fun syncDown(c: Context, cachedRecord: JSONObject? = null): Boolean = withContext(Dispatchers.IO) {
        if (!isLoggedIn) return@withContext false

        val record = cachedRecord ?: SupabaseManager.fetchProfile(c) ?: return@withContext false
        val avatar = record.optString("avatar_id", "")
        if (avatar.isNotEmpty()) userAvatarId = avatar

        val favsCompressed = record.optString("favorites_data", "")
        if (favsCompressed.isNotEmpty()) {
            runCatching {
                val decomp = SupabaseManager.decompressString(favsCompressed)
                if (decomp.isNotBlank() && decomp != "[]") {
                    FavoritesManager(c).setFavoritesFromRawJson(decomp)
                }
            }
        }

        val plsCompressed = record.optString("playlists_data", "")
        if (plsCompressed.isNotEmpty()) {
            runCatching {
                val decomp = SupabaseManager.decompressString(plsCompressed)
                if (decomp.isNotBlank() && decomp != "[]") {
                    PlaylistsManager(c).setPlaylistsFromRawJson(decomp)
                }
            }
        }

        lastSyncTime = System.currentTimeMillis()
        true
    }
}

object SupabaseManager {
    private const val SESSION_PREFS = "bisnor_session"
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    private val url: String get() = BuildConfig.SUPABASE_URL.trimEnd('/')
    private val anonKey: String get() = BuildConfig.SUPABASE_ANON_KEY

    private fun sessionPrefs(c: Context): SharedPreferences =
        c.getSharedPreferences(SESSION_PREFS, Context.MODE_PRIVATE)

    fun hasSession(c: Context?): Boolean {
        if (c == null) return false
        val token = sessionPrefs(c).getString("token", "") ?: ""
        return token.isNotBlank()
    }

    fun getUserId(c: Context): String = sessionPrefs(c).getString("user_id", "") ?: ""

    fun clearSession(c: Context) {
        sessionPrefs(c).edit().clear().apply()
    }

    private fun saveSession(c: Context, jsonStr: String): Boolean {
        return try {
            val obj = JSONObject(jsonStr)
            val accessToken = obj.optString("access_token", "")
            val userObj = obj.optJSONObject("user")
            val userId = userObj?.optString("id", "") ?: obj.optString("id", "")

            if (accessToken.isNotEmpty() && userId.isNotEmpty()) {
                sessionPrefs(c).edit()
                    .putString("token", accessToken)
                    .putString("user_id", userId)
                    .putString("refresh_token", obj.optString("refresh_token", ""))
                    .apply()
                true
            } else false
        } catch (e: Exception) {
            false
        }
    }

    internal fun usernameToEmail(username: String): String = "bisnor.${username.trim().lowercase()}@bisnor.app"

    private fun toBase64(bytes: ByteArray): String {
        return try {
            Base64.encodeToString(bytes, Base64.NO_WRAP)
        } catch (_: Throwable) {
            java.util.Base64.getEncoder().encodeToString(bytes)
        }
    }

    private fun fromBase64(str: String): ByteArray {
        return try {
            Base64.decode(str, Base64.NO_WRAP)
        } catch (_: Throwable) {
            java.util.Base64.getDecoder().decode(str)
        }
    }

    fun compressString(data: String): String {
        if (data.isBlank() || data == "[]") return ""
        val bos = ByteArrayOutputStream()
        GZIPOutputStream(bos).use { it.write(data.toByteArray(StandardCharsets.UTF_8)) }
        return toBase64(bos.toByteArray())
    }

    fun decompressString(compressedBase64: String): String {
        if (compressedBase64.isBlank()) return ""
        return runCatching {
            val bytes = fromBase64(compressedBase64)
            GZIPInputStream(ByteArrayInputStream(bytes)).bufferedReader(StandardCharsets.UTF_8).readText()
        }.getOrDefault("")
    }

    private fun executeRequest(
        c: Context,
        path: String,
        method: String = "GET",
        payload: JSONObject? = null,
        useAuthToken: Boolean = false,
        tokenOverride: String? = null
    ): Pair<Int, String> {
        if (url.isEmpty() || anonKey.isEmpty()) return Pair(500, "")

        val authToken = if (useAuthToken) sessionPrefs(c).getString("token", "") ?: "" else ""
        val bearerToken = tokenOverride ?: authToken.ifBlank { anonKey }

        val requestBuilder = Request.Builder()
            .url("${url}${path}")
            .addHeader("apikey", anonKey)
            .addHeader("Authorization", "Bearer ${bearerToken}")

        val body = payload?.toString()?.toRequestBody(jsonMediaType)
        when (method) {
            "POST" -> requestBuilder.post(body ?: "".toRequestBody(jsonMediaType))
            "PATCH" -> requestBuilder.patch(body ?: "".toRequestBody(jsonMediaType))
            "DELETE" -> requestBuilder.delete()
            else -> requestBuilder.get()
        }

        return try {
            client.newCall(requestBuilder.build()).execute().use { resp ->
                val responseBody = resp.body?.string() ?: ""
                Pair(resp.code, responseBody)
            }
        } catch (e: Exception) {
            Pair(0, e.message ?: "Network error")
        }
    }

    suspend fun signUp(c: Context, username: String, pass: String, avatarId: String): Pair<Boolean, String> =
        withContext(Dispatchers.IO) {
            try {
                val email = usernameToEmail(username)
                val body = JSONObject().apply {
                    put("email", email)
                    put("password", pass)
                    put("data", JSONObject().apply {
                        put("username", username)
                        put("avatar_id", avatarId)
                    })
                }

                val (code, responseStr) = executeRequest(c, "/auth/v1/signup", "POST", body, useAuthToken = false)
                if (code in 200..299) {
                    if (!saveSession(c, responseStr)) {
                        return@withContext Pair(false, Tr.s(R.string.s_a38159a))
                    }

                    // Ensure profile record exists in profiles table
                    val userId = getUserId(c)
                    if (userId.isNotEmpty()) {
                        val profileBody = JSONObject().apply {
                            put("user_id", userId)
                            put("username", username)
                            put("avatar_id", avatarId)
                        }
                        executeRequest(c, "/rest/v1/profiles", "POST", profileBody, useAuthToken = true)
                    }
                    Pair(true, Tr.s(R.string.s_d06602d))
                } else {
                    val lower = responseStr.lowercase()
                    val errorMsg = when {
                        lower.contains("already registered") || lower.contains("user_already_exists") ->
                            Tr.s(R.string.s_02aeece)
                        lower.contains("weak_password") || lower.contains("least") ->
                            Tr.s(R.string.s_d4ee14d)
                        lower.contains("email_address_invalid") ->
                            Tr.s(R.string.s_d80237b)
                        else -> Tr.s(R.string.s_c6c467e, code)
                    }
                    Pair(false, errorMsg)
                }
            } catch (e: Exception) {
                Pair(false, Tr.s(R.string.s_80a4a55, e.message))
            }
        }

    suspend fun signIn(
        c: Context,
        username: String,
        pass: String,
        askTotp: suspend () -> String?
    ): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val body = JSONObject().put("email", usernameToEmail(username)).put("password", pass)
        val (status, response) = executeRequest(c, "/auth/v1/token?grant_type=password", "POST", body)
        if (status !in 200..299) return@withContext false to Tr.s(R.string.s_e2db820)
        val session = runCatching { JSONObject(response) }.getOrNull()
            ?: return@withContext false to Tr.s(R.string.s_fa6920c)
        val token = session.optString("access_token")
        if (token.isBlank()) return@withContext false to Tr.s(R.string.s_fa6920c)
        val (userStatus, rawUser) = executeRequest(c, "/auth/v1/user", tokenOverride = token)
        if (userStatus !in 200..299) return@withContext false to Tr.s(R.string.s_fa6920c)
        val user = runCatching { JSONObject(rawUser) }.getOrNull()
            ?: return@withContext false to Tr.s(R.string.s_fa6920c)
        val factor = verifiedTotp(user)
        val authenticated = if (factor != null) {
            val code = askTotp() ?: return@withContext false to ""
            verifyTotp(c, factor, code, token)
                ?.apply { put("user", user) }
                ?: return@withContext false to Tr.s(R.string.auth_totp_invalid)
        } else session
        if (saveSession(c, authenticated.toString())) true to Tr.s(R.string.s_da89da9)
        else false to Tr.s(R.string.s_fa6920c)
    }

    private fun verifiedTotp(user: JSONObject): String? {
        val factors = user.optJSONArray("factors") ?: return null
        return (0 until factors.length()).mapNotNull { factors.optJSONObject(it) }
            .firstOrNull { it.optString("factor_type") == "totp" && it.optString("status") == "verified" }
            ?.optString("id")?.takeIf { it.isNotBlank() }
    }

    private fun verifyTotp(c: Context, factor: String, code: String, token: String): JSONObject? {
        if (!code.matches(Regex("[0-9]{6}")) || token.isBlank()) return null
        val path = "/auth/v1/factors/$factor"
        val (challenged, challengeBody) = executeRequest(c, "$path/challenge", "POST", JSONObject(), tokenOverride = token)
        if (challenged !in 200..299) return null
        val challenge = runCatching { JSONObject(challengeBody).optString("id") }.getOrNull()
        if (challenge.isNullOrBlank()) return null
        val body = JSONObject().put("challenge_id", challenge).put("code", code)
        val (verified, response) = executeRequest(c, "$path/verify", "POST", body, tokenOverride = token)
        return if (verified in 200..299) runCatching { JSONObject(response) }.getOrNull() else null
    }

    data class TotpEnrollment(val secret: String, val uri: String)

    sealed interface TotpSetupResult {
        data object Cancelled : TotpSetupResult
        data class Failure(val messageRes: Int) : TotpSetupResult
        data class Success(val codes: List<String>) : TotpSetupResult
    }

    suspend fun setupTotpAndIssueCodes(
        c: Context,
        askCode: suspend (TotpEnrollment?) -> String?
    ): TotpSetupResult = withContext(Dispatchers.IO) {
        val (status, rawUser) = executeRequest(c, "/auth/v1/user", useAuthToken = true)
        val user = if (status in 200..299) runCatching { JSONObject(rawUser) }.getOrNull() else null
        if (user == null) return@withContext TotpSetupResult.Failure(
            if (status == 401) R.string.auth_totp_sign_in_again else R.string.auth_totp_not_completed
        )
        val (ready, availability) = executeRequest(c, "/rest/v1/rpc/account_security_setup_available", "POST", JSONObject(), true)
        if (ready !in 200..299 || availability.trim() != "true") return@withContext TotpSetupResult.Failure(R.string.auth_totp_service_unavailable)

        val existingFactor = verifiedTotp(user)
        var newFactor: String? = null
        var verified = false
        try {
            var enrollment: TotpEnrollment? = null
            val factor = existingFactor ?: run {
                val factors = user.optJSONArray("factors") ?: JSONArray()
                for (index in 0 until factors.length()) {
                    val previous = factors.optJSONObject(index) ?: continue
                    if (previous.optString("status") != "unverified" ||
                        previous.optString("factor_type") != "totp" ||
                        previous.optString("friendly_name") != "Bisnor"
                    ) continue
                    val (removed, _) = executeRequest(c, "/auth/v1/factors/${previous.optString("id")}", "DELETE", useAuthToken = true)
                    if (removed !in 200..299 && removed != 404) {
                        return@withContext TotpSetupResult.Failure(R.string.auth_totp_not_completed)
                    }
                }
                val (enrolled, rawFactor) = executeRequest(c, "/auth/v1/factors", "POST",
                    JSONObject().put("factor_type", "totp").put("issuer", "Bisnor").put("friendly_name", "Bisnor"), true)
                val details = if (enrolled in 200..299) runCatching { JSONObject(rawFactor) }.getOrNull() else null
                val id = details?.optString("id")?.takeIf { it.isNotBlank() }
                    ?: return@withContext TotpSetupResult.Failure(R.string.auth_totp_not_completed)
                newFactor = id
                val totp = details.optJSONObject("totp")
                val secret = totp?.optString("secret").orEmpty()
                if (secret.isBlank()) return@withContext TotpSetupResult.Failure(R.string.auth_totp_not_completed)
                enrollment = TotpEnrollment(secret, totp?.optString("uri").orEmpty())
                id
            }
            val code = askCode(enrollment) ?: return@withContext TotpSetupResult.Cancelled
            val token = sessionPrefs(c).getString("token", "").orEmpty()
            val updated = verifyTotp(c, factor, code, token)?.apply { put("user", user) }
                ?: return@withContext TotpSetupResult.Failure(R.string.auth_totp_invalid)
            verified = true
            if (!saveSession(c, updated.toString())) {
                return@withContext TotpSetupResult.Failure(R.string.auth_totp_sign_in_again)
            }
            val (issued, rawCodes) = executeRequest(c, "/rest/v1/rpc/issue_account_recovery_codes", "POST", JSONObject(), true)
            val codes = if (issued in 200..299) runCatching {
                val list = JSONArray(rawCodes)
                (0 until list.length()).map { list.getString(it) }.takeIf { it.isNotEmpty() }
            }.getOrNull() else null
            if (codes == null) TotpSetupResult.Failure(R.string.auth_totp_codes_unavailable)
            else TotpSetupResult.Success(codes)
        } finally {
            if (!verified) newFactor?.let { executeRequest(c, "/auth/v1/factors/$it", "DELETE", useAuthToken = true) }
        }
    }

    suspend fun recoverPassword(c: Context, username: String, code: String, password: String): Boolean =
        withContext(Dispatchers.IO) {
            val body = JSONObject().put("username", username).put("code", code).put("password", password)
            val (status, response) = executeRequest(c, "/functions/v1/recover-account", "POST", body)
            status in 200..299 && runCatching { JSONObject(response).optBoolean("success") }.getOrDefault(false)
        }

    suspend fun claimLegacyAccount(c: Context, username: String, pass: String): Boolean =
        withContext(Dispatchers.IO) {
            if (!hasSession(c)) return@withContext false
            val body = JSONObject().apply {
                put("legacy_username", username)
                put("legacy_password", pass)
            }
            val (code, responseStr) = executeRequest(
                c,
                "/rest/v1/rpc/claim_legacy_account",
                "POST",
                body,
                useAuthToken = true
            )
            code in 200..299 && responseStr.trim().equals("true", ignoreCase = true)
        }

    suspend fun fetchProfile(c: Context): JSONObject? = withContext(Dispatchers.IO) {
        val userId = getUserId(c)
        if (userId.isEmpty() || !hasSession(c)) return@withContext null
        try {
            val (code, responseStr) = executeRequest(c, "/rest/v1/profiles?user_id=eq.${userId}&select=*", "GET", useAuthToken = true)
            if (code in 200..299) {
                val arr = JSONArray(responseStr)
                if (arr.length() > 0) arr.getJSONObject(0) else null
            } else null
        } catch (e: Exception) {
            null
        }
    }

    suspend fun patchProfile(c: Context, payload: JSONObject): Boolean = withContext(Dispatchers.IO) {
        val userId = getUserId(c)
        if (userId.isEmpty() || !hasSession(c)) return@withContext false
        try {
            val (code, _) = executeRequest(c, "/rest/v1/profiles?user_id=eq.${userId}", "PATCH", payload, useAuthToken = true)
            code in 200..299
        } catch (e: Exception) {
            false
        }
    }
}
