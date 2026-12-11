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

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GitOAuthTest {

    @Test
    fun `challenge matches the example in RFC 7636`() {
        assertEquals(
            "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM",
            Pkce.challenge("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"),
        )
    }

    @Test
    fun `verifier is long enough and url safe`() {
        val v = Pkce.verifier()
        assertTrue(v.length in 43..128)
        assertTrue(v.all { it.isLetterOrDigit() || it == '-' || it == '_' })
        assertNotEquals(v, Pkce.verifier())
    }

    @Test
    fun `state starts with the prefix the home page forwards`() {
        assertTrue(Pkce.state().startsWith(GitOAuthConfig.STATE_PREFIX))
    }

    @Test
    fun `authorize url carries the registered redirect, the challenge and the scope`() {
        val url = Pkce.authorizeUrl(GitHost.GITLAB, "fito.abc", "verifier")
        assertTrue(url.startsWith("https://gitlab.com/oauth/authorize?"))
        assertTrue(url.contains("client_id=${GitHost.GITLAB.clientId}"))
        assertTrue(url.contains("redirect_uri=https%3A%2F%2Fbarton-muller.github.io%2F"))
        assertTrue(url.contains("response_type=code"))
        assertTrue(url.contains("state=fito.abc"))
        assertTrue(url.contains("code_challenge=${Pkce.challenge("verifier")}"))
        assertTrue(url.contains("code_challenge_method=S256"))
        assertTrue(url.contains("scope=api"))
    }

    @Test
    fun `codeberg asks for no scope`() {
        assertTrue(!Pkce.authorizeUrl(GitHost.CODEBERG, "fito.abc", "v").contains("scope="))
    }
}
