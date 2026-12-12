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

import android.app.Activity
import android.net.Uri
import android.os.Bundle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.concurrent.thread

/** Tells the sync screen that a sign-in finished, or failed with a message. */
object GitSignInResult {
    class Result(val id: Int, val error: String?)

    private val _latest = MutableStateFlow(Result(0, null))
    val latest: StateFlow<Result> = _latest.asStateFlow()

    private val _working = MutableStateFlow(false)

    /** True from the moment the browser comes back until the tokens are in. */
    val working: StateFlow<Boolean> = _working.asStateFlow()

    fun started() {
        _working.value = true
    }

    fun post(error: String?) {
        _working.value = false
        _latest.value = Result(_latest.value.id + 1, error)
    }
}

/**
 * Where the browser comes back to after GitLab or Codeberg sign-in: https://barton-muller.github.io/ forwards the answer
 * to de.tadris.fitness://oauth. Checks it against the sign-in that was started, trades the code for tokens and closes.
 */
class GitOAuthActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        finishWith(intent?.data)
    }

    override fun onNewIntent(intent: android.content.Intent?) {
        super.onNewIntent(intent)
        finishWith(intent?.data)
    }

    private fun finishWith(data: Uri?) {
        val code = data?.getQueryParameter("code")
        val state = data?.getQueryParameter("state")
        val error = data?.getQueryParameter("error_description") ?: data?.getQueryParameter("error")
        val account = GitAccount(applicationContext)
        GitSignInResult.started()
        thread(name = "git-sign-in") {
            val failure = try {
                account.finish(code, state, error)
                null
            } catch (e: Exception) {
                e.message ?: e.toString()
            }
            GitSignInResult.post(failure)
            runOnUiThread { finish() }
        }
    }
}
