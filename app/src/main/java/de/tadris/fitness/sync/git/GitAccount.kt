/*
 * Copyright (c) 2026 barton-muller
 *
 * This file is part of FitoTrack
 *
 * FitoTrack is free software: you can redistribute it and/or modify
 *     it under the terms of the GNU General Public License as published by
 *     the Free Software Foundation, either version 3 of the License, or
 *     (at your option) any later version.
 *
 *     FitoTrack is distributed in the hope that it will be useful,
 *     but WITHOUT ANY WARRANTY; without even the implied warranty of
 *     MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *     GNU General Public License for more details.
 *
 *     You should have received a copy of the GNU General Public License
 *     along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */

package de.tadris.fitness.sync.git

import android.content.Context
import de.tadris.fitness.sync.github.GitHubHttp
import de.tadris.fitness.sync.github.TokenVault
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

/** A repo on a git host that is signed in to: [url] is what git clones from. */
class HostRepo(val full: String, val branch: String, val url: String)

/**
 * A sign-in to GitLab or Codeberg. Access and refresh tokens are kept encrypted with the Keystore key,
 * the access token is renewed shortly before it expires. Without a signed-in account every call says so.
 */
class GitAccount(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    val host: GitHost? get() = GitHost.of(prefs.getString(KEY_HOST, null))
    val login: String? get() = prefs.getString(KEY_LOGIN, null)
    fun signedIn() = host != null && prefs.contains(KEY_ACCESS)

    fun signOut() {
        prefs.edit().clear().apply()
    }

    /** Remembers a sign-in that has been started, so the answer can be checked when it comes back. */
    fun startPending(host: GitHost, state: String, verifier: String) {
        prefs.edit().putString(KEY_P_HOST, host.id).putString(KEY_P_STATE, state).putString(KEY_P_VERIFIER, verifier).apply()
    }

    /** Finishes a sign-in with the answer the host sent back. Throws with a readable message when it cannot. */
    fun finish(code: String?, state: String?, error: String?) {
        val host = GitHost.of(prefs.getString(KEY_P_HOST, null))
        val expected = prefs.getString(KEY_P_STATE, null)
        val verifier = prefs.getString(KEY_P_VERIFIER, null)
        prefs.edit().remove(KEY_P_HOST).remove(KEY_P_STATE).remove(KEY_P_VERIFIER).apply()
        if (host == null || expected == null || verifier == null || state != expected) throw IOException("This sign-in was not started here. Try again.")
        if (error != null) throw IOException("${host.title}: $error")
        if (code == null) throw IOException("${host.title} sent no code. Try again.")
        val t = exchange(host, "grant_type=authorization_code&code=${enc(code)}&redirect_uri=${enc(GitOAuthConfig.REDIRECT)}&code_verifier=${enc(verifier)}")
        store(host, t, null)
        val name = runCatching {
            val u = JSONObject(GitHubHttp.request("GET", host.origin + host.userPath, t.access, accept = "application/json").text)
            u.optString("username").ifEmpty { u.optString("login") }.ifEmpty { null }
        }.getOrNull()
        prefs.edit().putString(KEY_LOGIN, name ?: "${host.title} user").apply()
    }

    /** A valid access token, renewed when it is about to expire. Null when signed out or the refresh was refused. */
    @Synchronized
    fun token(): String? {
        val host = host ?: return null
        val access = prefs.getString(KEY_ACCESS, null)?.let { TokenVault.decrypt(it) } ?: return null
        if (prefs.getLong(KEY_EXPIRES, 0) - SKEW_MS > System.currentTimeMillis()) return access
        val refresh = prefs.getString(KEY_REFRESH, null)?.let { TokenVault.decrypt(it) }
        if (refresh == null) { signOut(); return null }
        return try {
            val t = exchange(host, "grant_type=refresh_token&refresh_token=${enc(refresh)}")
            store(host, t, refresh)
            t.access
        } catch (e: TokenRefused) {
            signOut()
            null
        }
    }

    /** The repos the person can write to. */
    fun repos(): List<HostRepo> {
        val host = host ?: throw IOException("Not signed in")
        val token = token() ?: throw IOException("Signed out. Sign in again.")
        return when (host) {
            GitHost.GITLAB -> parse(get(host, token, "/api/v4/projects?membership=true&min_access_level=30&simple=true&order_by=last_activity_at&per_page=100")) {
                HostRepo(it.getString("path_with_namespace"), it.optString("default_branch"), it.getString("http_url_to_repo"))
            }
            GitHost.CODEBERG -> parse(get(host, token, "/api/v1/user/repos?limit=50")) {
                if (it.optJSONObject("permissions")?.optBoolean("push", true) == false) null
                else HostRepo(it.getString("full_name"), it.optString("default_branch"), it.getString("clone_url"))
            }
        }
    }

    /** A private repo with a first commit (a README), which the git transport needs before it can push. */
    fun createRepo(name: String, description: String): HostRepo {
        val host = host ?: throw IOException("Not signed in")
        val token = token() ?: throw IOException("Signed out. Sign in again.")
        val (path, body) = when (host) {
            GitHost.GITLAB -> "/api/v4/projects" to JSONObject().put("name", name).put("path", name).put("description", description).put("visibility", "private").put("initialize_with_readme", true)
            GitHost.CODEBERG -> "/api/v1/user/repos" to JSONObject().put("name", name).put("description", description).put("private", true).put("auto_init", true)
        }
        val r = GitHubHttp.request("POST", host.origin + path, token, body.toString().toByteArray(), "application/json", "application/json")
        if (!r.ok) throw IOException("${host.title} ${r.code}: ${runCatching { JSONObject(r.text).let { it.optString("message").ifEmpty { it.optString("error") } } }.getOrDefault("")}")
        val j = JSONObject(r.text)
        return when (host) {
            GitHost.GITLAB -> HostRepo(j.getString("path_with_namespace"), j.optString("default_branch"), j.getString("http_url_to_repo"))
            GitHost.CODEBERG -> HostRepo(j.getString("full_name"), j.optString("default_branch"), j.getString("clone_url"))
        }
    }

    private fun get(host: GitHost, token: String, path: String): JSONArray {
        val r = GitHubHttp.request("GET", host.origin + path, token, accept = "application/json")
        if (!r.ok) throw IOException("${host.title} ${r.code}")
        return JSONArray(r.text)
    }

    private fun <T : Any> parse(a: JSONArray, pick: (JSONObject) -> T?): List<T> =
        (0 until a.length()).mapNotNull { pick(a.getJSONObject(it)) }

    private class Tokens(val access: String, val refresh: String?, val expiresInSeconds: Long)

    private class TokenRefused(message: String) : IOException(message)

    private fun exchange(host: GitHost, form: String): Tokens {
        val r = GitHubHttp.request(
            "POST", host.origin + host.tokenPath,
            body = "client_id=${enc(host.clientId)}&$form".toByteArray(),
            contentType = "application/x-www-form-urlencoded", accept = "application/json",
        )
        val j = runCatching { JSONObject(r.text) }.getOrNull() ?: throw IOException("${host.title} ${r.code}")
        if (j.has("error")) {
            val message = j.optString("error_description").ifEmpty { j.getString("error") }
            if (j.getString("error") == "invalid_grant" || r.code == 400 || r.code == 401) throw TokenRefused(message)
            throw IOException(message)
        }
        return Tokens(j.getString("access_token"), j.optString("refresh_token").ifEmpty { null }, j.optLong("expires_in", DEFAULT_EXPIRY_S))
    }

    private fun store(host: GitHost, t: Tokens, previousRefresh: String?) {
        prefs.edit()
            .putString(KEY_HOST, host.id)
            .putString(KEY_ACCESS, TokenVault.encrypt(t.access))
            .putLong(KEY_EXPIRES, System.currentTimeMillis() + t.expiresInSeconds * 1000)
            .apply {
                (t.refresh ?: previousRefresh)?.let { putString(KEY_REFRESH, TokenVault.encrypt(it)) } ?: remove(KEY_REFRESH)
            }
            .apply()
    }

    private fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8")

    private companion object {
        const val PREFS = "git_account"
        const val KEY_HOST = "host"
        const val KEY_LOGIN = "login"
        const val KEY_ACCESS = "access"
        const val KEY_REFRESH = "refresh"
        const val KEY_EXPIRES = "expiresAt"
        const val KEY_P_HOST = "pendingHost"
        const val KEY_P_STATE = "pendingState"
        const val KEY_P_VERIFIER = "pendingVerifier"
        const val SKEW_MS = 5 * 60_000L
        const val DEFAULT_EXPIRY_S = 3600L
    }
}
