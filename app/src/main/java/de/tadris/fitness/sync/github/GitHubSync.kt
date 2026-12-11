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

import android.content.Context
import de.tadris.fitness.Instance
import de.tadris.fitness.data.ExportTargetConfiguration
import de.tadris.fitness.data.autoexport.source.ExportSource
import de.tadris.fitness.sync.PreferencesBaseStore
import de.tadris.fitness.sync.SyncBase
import de.tadris.fitness.sync.SyncEngine
import de.tadris.fitness.sync.SyncOptions
import de.tadris.fitness.sync.SyncReport
import de.tadris.fitness.sync.git.GitAccount
import de.tadris.fitness.sync.git.GitRemote
import de.tadris.fitness.sync.git.HostRepo
import java.io.IOException
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/** The repo chosen on GitHub, the options, and the sync of this device with it. */
class GitHubSync(context: Context) {

    private val context = context.applicationContext
    private val prefs = this.context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val baseStore = PreferencesBaseStore(prefs, KEY_BASE)
    val auth = GitHubAuth(this.context)
    val gitAccount = GitAccount(this.context)

    var repo: String?
        get() = prefs.getString(KEY_REPO, null)
        private set(value) = prefs.edit().putString(KEY_REPO, value).apply()

    var branch: String
        get() = prefs.getString(KEY_BRANCH, "main") ?: "main"
        private set(value) = prefs.edit().putString(KEY_BRANCH, value).apply()

    var lastSyncMessage: String?
        get() = prefs.getString(KEY_LAST_MESSAGE, null)
        set(value) = prefs.edit().putString(KEY_LAST_MESSAGE, value).apply()

    /** Remove a workout's GPX from the repo when the workout was deleted on this device. The git history keeps it. */
    var deleteFromRepo: Boolean
        get() = prefs.getBoolean(KEY_DELETE_FROM_REPO, true)
        set(value) = prefs.edit().putBoolean(KEY_DELETE_FROM_REPO, value).apply()

    /** Delete a workout here when its GPX was deleted from the repo. Otherwise it is uploaded again. */
    var deleteHere: Boolean
        get() = prefs.getBoolean(KEY_DELETE_HERE, false)
        set(value) = prefs.edit().putBoolean(KEY_DELETE_HERE, value).apply()

    var syncSettings: Boolean
        get() = prefs.getBoolean(KEY_SYNC_SETTINGS, true)
        set(value) = prefs.edit().putBoolean(KEY_SYNC_SETTINGS, value).apply()

    /** Address of a repo on another git host, set when that is used instead of a GitHub repo. */
    var gitUrl: String?
        get() = prefs.getString(KEY_GIT_URL, null)
        private set(value) = prefs.edit().putString(KEY_GIT_URL, value).apply()

    private val gitBranch: String get() = prefs.getString(KEY_GIT_BRANCH, "main") ?: "main"

    /** True when [gitUrl] is reached with the GitLab or Codeberg sign-in instead of a pasted token. */
    val gitViaAccount: Boolean get() = prefs.getBoolean(KEY_GIT_VIA_ACCOUNT, false)

    /** What the sync works with: the git address if there is one, otherwise the chosen GitHub repo. */
    val target: String? get() = gitUrl ?: repo

    fun api() = GitHubApi(auth.token() ?: throw IllegalStateException("Not signed in"))

    /** Uses [choice] for syncing and makes sure that new workouts are synced after they are recorded. */
    fun chooseRepo(choice: RepoChoice) {
        gitUrl = null
        repo = choice.full
        branch = choice.branch
        installExportTarget(JSONObject().put("repo", choice.full).put("branch", choice.branch))
        baseStore.clear()
    }

    /** Uses a repo of the GitLab or Codeberg account. The token is renewed behind the scenes, so none is stored here. */
    fun useGitAccount(repo: HostRepo) {
        val name = repo.branch.ifEmpty { "main" }
        prefs.edit().remove(KEY_GIT_TOKEN).putString(KEY_GIT_BRANCH, name).putBoolean(KEY_GIT_VIA_ACCOUNT, true).apply()
        gitUrl = repo.url
        installExportTarget(JSONObject().put("repo", repo.url).put("branch", name))
        baseStore.clear()
    }

    /** Checks that the repo at [url] can be reached with [token]. Returns how many files the branch has. */
    fun checkGit(url: String, branch: String, token: String): Int = gitRemote(url, branch, token).fetch().files.size

    /** Syncs with the git repo at [url] instead of a GitHub repo. The token is kept encrypted. */
    fun useGit(url: String, branch: String, token: String) {
        prefs.edit().putString(KEY_GIT_TOKEN, TokenVault.encrypt(token)).putString(KEY_GIT_BRANCH, branch).putBoolean(KEY_GIT_VIA_ACCOUNT, false).apply()
        gitUrl = url
        installExportTarget(JSONObject().put("repo", url).put("branch", branch))
        baseStore.clear()
    }

    fun disconnectGit() {
        removeExportTargets()
        prefs.edit().remove(KEY_GIT_URL).remove(KEY_GIT_TOKEN).remove(KEY_GIT_VIA_ACCOUNT).apply()
        baseStore.clear()
    }

    /** Signs out of GitLab or Codeberg, and stops syncing with a repo that was reached through that sign-in. */
    fun signOutGit() {
        gitAccount.signOut()
        if (gitViaAccount) disconnectGit()
    }

    private fun gitToken(): String? =
        if (gitViaAccount) gitAccount.token() ?: throw IOException("Signed out. Sign in again in the sync settings.")
        else prefs.getString(KEY_GIT_TOKEN, null)?.let { TokenVault.decrypt(it) }

    private fun gitRemote(url: String, branch: String, token: String?) =
        GitRemote(url, branch, token, File(context.filesDir, "git-sync/${sha256(url + "\n" + branch)}"))

    private fun sha256(text: String) =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }.take(16)

    private fun installExportTarget(data: JSONObject) {
        removeExportTargets()
        Instance.getInstance(context).db.exportTargetDao().insert(ExportTargetConfiguration().also {
            it.source = ExportSource.EXPORT_SOURCE_WORKOUT_GPX
            it.type = GitHubConfig.TARGET_TYPE
            it.data = data.toString()
        })
        GitSyncWorker.plan(context)
    }

    fun signOut() {
        auth.signOut()
        if (gitUrl == null) {
            removeExportTargets()
            baseStore.clear()
        }
        prefs.edit().remove(KEY_REPO).apply()
    }

    /** Earlier builds remembered which file held which workout; that is what the engine keeps as its base now. */
    private fun migrateLegacyState() {
        if (prefs.contains(KEY_BASE)) return
        val legacy = prefs.getStringSet(LEGACY_FILES, null) ?: return
        val files = legacy.mapNotNull { entry ->
            entry.split('\t', limit = 2).takeIf { it.size == 2 }?.let { (start, path) -> start.toLongOrNull()?.let { path to it } }
        }.toMap()
        baseStore.save(SyncBase(files))
        prefs.edit().remove(LEGACY_FILES).remove("handled").remove("starts").remove("lastLocal").remove("lastRemote").apply()
    }

    /** Brings the workouts and settings of this device and the repo to the same state. */
    fun sync(): SyncReport = synchronized(LOCK) {
        val git = gitUrl
        val repo = repo
        if (git == null && repo == null) throw IllegalStateException("No repo chosen")
        migrateLegacyState()
        SyncEngine(
            remote = if (git != null) {
                gitRemote(git, gitBranch, gitToken())
            } else {
                GitHubRemote(api(), repo!!, branch)
            },
            device = AndroidDeviceSide(context),
            baseStore = baseStore,
            options = SyncOptions(deleteFromRepo, deleteHere, syncSettings),
            folder = GitHubConfig.FOLDER,
        ).run()
    }

    private fun removeExportTargets() {
        GitSyncWorker.cancel(context)
        val dao = Instance.getInstance(context).db.exportTargetDao()
        dao.findAllFor(ExportSource.EXPORT_SOURCE_WORKOUT_GPX)
            .filter { it.type == GitHubConfig.TARGET_TYPE }
            .forEach { dao.delete(it) }
    }

    private companion object {
        const val PREFS = "github_sync"
        const val KEY_REPO = "repo"
        const val KEY_BRANCH = "branch"
        const val KEY_BASE = "base"
        const val KEY_GIT_URL = "gitUrl"
        const val KEY_GIT_BRANCH = "gitBranch"
        const val KEY_GIT_TOKEN = "gitToken"
        const val KEY_GIT_VIA_ACCOUNT = "gitViaAccount"
        const val LEGACY_FILES = "files"
        const val KEY_LAST_MESSAGE = "lastMessage"
        const val KEY_DELETE_FROM_REPO = "deleteRemote"
        const val KEY_DELETE_HERE = "deleteHere"
        const val KEY_SYNC_SETTINGS = "syncSettings"

        /** The screen and the upload after a recording can start a sync at the same time. */
        val LOCK = Any()
    }
}
