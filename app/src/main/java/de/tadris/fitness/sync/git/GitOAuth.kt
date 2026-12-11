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

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/** The git hosts that can be signed in to: public OAuth apps (no secret), authorization code with PKCE. */
enum class GitHost(
    val id: String,
    val title: String,
    val origin: String,
    val authorizePath: String,
    val tokenPath: String,
    val userPath: String,
    val scope: String?,
    val clientId: String,
) {
    GITLAB("gitlab", "GitLab", "https://gitlab.com", "/oauth/authorize", "/oauth/token", "/api/v4/user", "api", "ffcb956a1702528e0e6c21af6a4d744822ad3d4ff91677bb9919436dec61a263"),
    CODEBERG("codeberg", "Codeberg", "https://codeberg.org", "/login/oauth/authorize", "/login/oauth/access_token", "/api/v1/user", null, "9eaa1081-32a6-4969-8ffd-c4e69daa65e2");

    companion object {
        fun of(id: String?) = entries.firstOrNull { it.id == id }
    }
}

object GitOAuthConfig {
    /** The one redirect address registered with the hosts. Its page hands the answer to [APP_URI] when the state starts with [STATE_PREFIX]. */
    const val REDIRECT = "https://barton-muller.github.io/"
    const val APP_URI = "de.tadris.fitness://oauth"
    const val STATE_PREFIX = "fito."
    /** The name of the repo that "New" creates, or reuses when it already exists. Any repo can be chosen instead. */
    const val DEFAULT_REPO = "app-data"
}

object Pkce {
    private val random = SecureRandom()
    private val url64 = Base64.getUrlEncoder().withoutPadding()

    private fun randomText(bytes: Int) = url64.encodeToString(ByteArray(bytes).also { random.nextBytes(it) })

    fun verifier() = randomText(48)

    fun state() = GitOAuthConfig.STATE_PREFIX + randomText(16)

    fun challenge(verifier: String): String =
        url64.encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))

    private fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8")

    fun authorizeUrl(host: GitHost, state: String, verifier: String): String {
        val q = buildList {
            add("client_id" to host.clientId)
            add("redirect_uri" to GitOAuthConfig.REDIRECT)
            add("response_type" to "code")
            add("state" to state)
            add("code_challenge" to challenge(verifier))
            add("code_challenge_method" to "S256")
            host.scope?.let { add("scope" to it) }
        }.joinToString("&") { (k, v) -> "$k=${enc(v)}" }
        return "${host.origin}${host.authorizePath}?$q"
    }
}
