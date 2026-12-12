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

package de.tadris.fitness.sync.github

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import de.tadris.fitness.R
import de.tadris.fitness.sync.SettingsOutcome
import de.tadris.fitness.sync.git.GitHost
import de.tadris.fitness.sync.git.GitSignInResult
import de.tadris.fitness.sync.git.HostRepo
import de.tadris.fitness.sync.git.Pkce
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

data class GitHubSyncUiState(
    val signedIn: Boolean = false,
    val login: String? = null,
    /** The repo or git address that is synced with, null while none is chosen. */
    val repo: String? = null,
    /** True when [repo] is the address of a repo on another git host. */
    val isGit: Boolean = false,
    /** Repos the GitHub App can reach; null until they have been loaded. */
    val repos: List<RepoChoice>? = null,
    val loadingRepos: Boolean = false,
    /** The GitLab or Codeberg account that is signed in, null when none is. */
    val gitHost: GitHost? = null,
    val gitLogin: String? = null,
    /** Repos of that account; null until they have been loaded. */
    val gitRepos: List<HostRepo>? = null,
    /** Set while the person has to enter the code on GitHub. */
    val deviceCode: DeviceCode? = null,
    val pollStatus: String = "",
    val busy: Boolean = false,
    val message: String = "",
    val diagnostics: String = "",
    val deleteFromRepo: Boolean = true,
    val deleteHere: Boolean = false,
    val syncSettings: Boolean = true,
)

class GitHubSyncViewModel(application: Application) : AndroidViewModel(application) {

    private val sync = GitHubSync(application)

    private val _uiState = MutableStateFlow(
        GitHubSyncUiState(
            signedIn = sync.auth.signedIn(),
            login = sync.auth.login(),
            gitHost = sync.gitAccount.host.takeIf { sync.gitAccount.signedIn() },
            gitLogin = sync.gitAccount.login,
            repo = sync.target,
            isGit = sync.gitUrl != null,
            message = sync.lastSyncMessage.orEmpty(),
            deleteFromRepo = sync.deleteFromRepo,
            deleteHere = sync.deleteHere,
            syncSettings = sync.syncSettings,
        )
    )
    val uiState: StateFlow<GitHubSyncUiState> = _uiState.asStateFlow()

    private var signInJob: Job? = null

    init {
        if (_uiState.value.signedIn && _uiState.value.repo == null) loadRepos()
        else if (_uiState.value.gitHost != null && _uiState.value.repo == null) loadGitRepos()
        val seen = GitSignInResult.latest.value.id
        viewModelScope.launch {
            GitSignInResult.working.collect { working ->
                if (working) _uiState.update { it.copy(busy = true, message = getString(R.string.githubSyncSigningIn)) }
            }
        }
        viewModelScope.launch {
            GitSignInResult.latest.collect { r ->
                if (r.id == seen) return@collect
                if (r.error != null) {
                    _uiState.update { it.copy(message = r.error, busy = false) }
                } else {
                    _uiState.update { it.copy(gitHost = sync.gitAccount.host, gitLogin = sync.gitAccount.login, message = "") }
                    loadGitRepos()
                }
            }
        }
    }

    /** Opens GitLab or Codeberg in [openBrowser]. The answer arrives at GitOAuthActivity, which tells this screen. */
    fun signInGit(host: GitHost, openBrowser: (String) -> Unit) {
        val verifier = Pkce.verifier()
        val state = Pkce.state()
        sync.gitAccount.startPending(host, state, verifier)
        _uiState.update { it.copy(message = "") }
        openBrowser(Pkce.authorizeUrl(host, state, verifier))
    }

    fun signOutGit() {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { sync.signOutGit() }
            _uiState.update {
                it.copy(gitHost = null, gitLogin = null, gitRepos = null, repo = sync.target, isGit = sync.gitUrl != null, message = "")
            }
        }
    }

    fun loadGitRepos() {
        viewModelScope.launch {
            _uiState.update { it.copy(busy = true, loadingRepos = true, gitRepos = null, message = "") }
            try {
                val repos = withContext(Dispatchers.IO) { sync.gitAccount.repos() }
                _uiState.update { it.copy(gitRepos = repos, message = if (repos.isEmpty()) getString(R.string.githubSyncNoRepos) else "") }
            } catch (e: Exception) {
                fail(e)
            } finally {
                _uiState.update { it.copy(busy = false, loadingRepos = false) }
            }
        }
    }

    fun chooseGitRepo(repo: HostRepo) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { sync.useGitAccount(repo) }
            _uiState.update { it.copy(repo = repo.url, isGit = true, message = "") }
        }
    }

    /** Uses the account's app-data repo when it has one, otherwise creates it (private). */
    fun createGitRepo(name: String) {
        val repoName = name.trim()
        if (!REPO_NAME.matches(repoName)) { _uiState.update { it.copy(message = getString(R.string.githubSyncNameInvalid)) }; return }
        viewModelScope.launch {
            _uiState.update { it.copy(busy = true, message = getString(R.string.githubSyncCreating)) }
            try {
                val repo = withContext(Dispatchers.IO) {
                    sync.gitAccount.repos().firstOrNull { it.full.substringAfterLast('/') == repoName }
                        ?: sync.gitAccount.createRepo(repoName, getString(R.string.githubSyncRepoDescription))
                }
                chooseGitRepo(repo)
            } catch (e: Exception) {
                fail(e)
            } finally {
                _uiState.update { it.copy(busy = false) }
            }
        }
    }

    /**
     * Starts the device flow. [openBrowser] shows the GitHub page where the code is entered,
     * [onSignedIn] is called once GitHub has handed out a token.
     */
    fun signIn(openBrowser: (String) -> Unit, onSignedIn: () -> Unit) {
        signInJob?.cancel()
        signInJob = viewModelScope.launch {
            try {
                _uiState.update { it.copy(pollStatus = "", message = "") }
                val code = try {
                    withContext(Dispatchers.IO) { sync.auth.startDeviceFlow() }
                } catch (e: IOException) {
                    throw IOException(getString(R.string.githubSyncStartFailed, describe(e)), e)
                }
                _uiState.update { it.copy(deviceCode = code) }
                copyToClipboard(code.userCode)
                openBrowser(code.verificationUri)
                val token = sync.auth.awaitToken(code) { status -> _uiState.update { it.copy(pollStatus = status) } }
                val login = withContext(Dispatchers.IO) { runCatching { GitHubApi(token).login() }.getOrNull() }
                sync.auth.save(token, login)
                _uiState.update { it.copy(signedIn = true, login = login) }
                onSignedIn()
                loadRepos()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                fail(e)
            } finally {
                _uiState.update { it.copy(deviceCode = null) }
            }
        }
    }

    fun cancelSignIn() {
        signInJob?.cancel()
        _uiState.update { it.copy(deviceCode = null) }
    }

    fun signOut() {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { sync.signOut() }
            _uiState.update {
                GitHubSyncUiState(
                    repo = sync.target, isGit = sync.gitUrl != null,
                    deleteFromRepo = it.deleteFromRepo, deleteHere = it.deleteHere, syncSettings = it.syncSettings,
                )
            }
        }
    }

    fun loadRepos() {
        viewModelScope.launch {
            _uiState.update { it.copy(busy = true, loadingRepos = true, repos = null, message = "") }
            try {
                val repos = withContext(Dispatchers.IO) { sync.api().repos() }
                _uiState.update {
                    it.copy(repos = repos, message = if (repos.isEmpty()) getString(R.string.githubSyncNoRepos) else "")
                }
            } catch (e: Exception) {
                fail(e)
            } finally {
                _uiState.update { it.copy(busy = false, loadingRepos = false) }
            }
        }
    }

    fun chooseRepo(choice: RepoChoice) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { sync.chooseRepo(choice) }
            _uiState.update { it.copy(repo = choice.full, isGit = false, message = "") }
        }
    }

    /** Lets the person pick another repo. */
    fun changeRepo() {
        if (_uiState.value.isGit) {
            viewModelScope.launch {
                withContext(Dispatchers.IO) { sync.disconnectGit() }
                _uiState.update { it.copy(repo = null, isGit = false, message = "") }
                if (_uiState.value.signedIn) loadRepos() else if (_uiState.value.gitHost != null) loadGitRepos()
            }
        } else {
            _uiState.update { it.copy(repo = null) }
            loadRepos()
        }
    }

    /** Uses a repo on any git host, reached with an access token. Checks that it can be reached first. */
    fun connectGit(url: String, branch: String, token: String) {
        val address = url.trim()
        if (!address.startsWith("https://")) {
            _uiState.update { it.copy(message = getString(R.string.githubSyncGitNeedsHttps)) }
            return
        }
        val name = branch.trim().ifEmpty { "main" }
        viewModelScope.launch {
            _uiState.update { it.copy(busy = true, message = getString(R.string.githubSyncGitChecking)) }
            try {
                val files = withContext(Dispatchers.IO) {
                    sync.checkGit(address, name, token.trim()).also { sync.useGit(address, name, token.trim()) }
                }
                _uiState.update { it.copy(repo = address, isGit = true, message = getString(R.string.githubSyncGitConnected, files)) }
            } catch (e: Exception) {
                fail(e)
            } finally {
                _uiState.update { it.copy(busy = false) }
            }
        }
    }

    /**
     * Creates a private repo and uses it. When the GitHub App cannot reach the new repo yet,
     * [openInstallPage] sends the person to GitHub to add it.
     */
    fun createRepo(name: String, openInstallPage: () -> Unit) {
        val repoName = name.trim()
        if (!REPO_NAME.matches(repoName)) { _uiState.update { it.copy(message = getString(R.string.githubSyncNameInvalid)) }; return }
        viewModelScope.launch {
            _uiState.update { it.copy(busy = true, message = getString(R.string.githubSyncCreating)) }
            try {
                val have = withContext(Dispatchers.IO) { sync.api().repos() }.firstOrNull { it.full.substringAfterLast('/') == repoName }
                val made = have ?: withContext(Dispatchers.IO) { createNamedRepo(repoName) }
                val reachable = have != null || withContext(Dispatchers.IO) { sync.api().repos() }.any { it.full == made.full }
                if (reachable) {
                    chooseRepo(made)
                } else {
                    _uiState.update { it.copy(message = getString(R.string.githubSyncInstallNew, made.full)) }
                    openInstallPage()
                }
            } catch (e: Exception) {
                fail(e)
            } finally {
                _uiState.update { it.copy(busy = false) }
            }
        }
    }

    private fun createNamedRepo(repoName: String): RepoChoice = try {
        sync.api().createRepo(repoName, getString(R.string.githubSyncRepoDescription))
    } catch (e: GitHubHttpException) {
        if (e.code == HTTP_UNPROCESSABLE) throw IOException(getString(R.string.githubSyncNameTaken, repoName), e) else throw e
    }

    fun syncNow() {
        viewModelScope.launch {
            _uiState.update { it.copy(busy = true, message = getString(R.string.githubSyncRunning)) }
            try {
                val r = withContext(Dispatchers.IO) { sync.sync() }
                val message = getString(
                    R.string.githubSyncDone, r.imported, r.uploaded, r.removedFromRemote, r.removedHere, r.failed,
                    getString(settingsText(r.settings)),
                ) + (r.firstError?.let { "\n$it" } ?: "")
                sync.lastSyncMessage = message
                _uiState.update { it.copy(message = message) }
            } catch (e: Exception) {
                fail(e)
            } finally {
                _uiState.update { it.copy(busy = false) }
            }
        }
    }

    fun runDiagnostics() {
        viewModelScope.launch {
            _uiState.update { it.copy(busy = true, diagnostics = getString(R.string.githubSyncRunning)) }
            val report = withContext(Dispatchers.IO) { NetworkDiagnostics.run(getApplication()) }
            _uiState.update { it.copy(busy = false, diagnostics = report) }
        }
    }

    fun setDeleteFromRepo(value: Boolean) {
        sync.deleteFromRepo = value
        _uiState.update { it.copy(deleteFromRepo = value) }
    }

    fun setDeleteHere(value: Boolean) {
        sync.deleteHere = value
        _uiState.update { it.copy(deleteHere = value) }
    }

    fun setSyncSettings(value: Boolean) {
        sync.syncSettings = value
        _uiState.update { it.copy(syncSettings = value) }
    }

    private fun settingsText(outcome: SettingsOutcome) = when (outcome) {
        SettingsOutcome.OFF -> R.string.githubSyncSettingsOff
        SettingsOutcome.UNCHANGED -> R.string.githubSyncSettingsUnchanged
        SettingsOutcome.SAVED -> R.string.githubSyncSettingsSaved
        SettingsOutcome.APPLIED -> R.string.githubSyncSettingsApplied
        SettingsOutcome.MERGED -> R.string.githubSyncSettingsMerged
    }

    private fun fail(e: Throwable) {
        _uiState.update { it.copy(message = describe(e)) }
    }

    private fun describe(e: Throwable): String = when (e) {
        is UnknownHostException, is SocketTimeoutException, is ConnectException ->
            getString(R.string.githubSyncNetworkError, e.javaClass.simpleName, e.message.orEmpty())
        else -> e.message ?: e.toString()
    }

    private fun copyToClipboard(text: String) {
        val clipboard = getApplication<Application>().getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("GitHub code", text))
    }

    private fun getString(id: Int, vararg args: Any) = getApplication<Application>().getString(id, *args)

    private companion object {
        const val HTTP_UNPROCESSABLE = 422
        val REPO_NAME = Regex("[A-Za-z0-9._-]{1,100}")
    }
}
