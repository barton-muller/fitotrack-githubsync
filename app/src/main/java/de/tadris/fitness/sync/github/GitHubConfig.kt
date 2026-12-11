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

object GitHubConfig {
    const val CLIENT_ID = "Iv23lihHWliLieWSJOOh"
    const val APP_SLUG = "fitotrack-githubsync"
    const val FOLDER = "fitness"
    /** What "New" creates, or reuses when the repo already exists. Any repo can be chosen instead. */
    const val NEW_REPO_NAME = "app-data"
    const val TARGET_TYPE = "github"
    const val INSTALL_URL = "https://github.com/apps/$APP_SLUG/installations/new"
}
