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

package de.tadris.fitness.sync

import org.json.JSONObject
import java.time.Instant
import java.time.ZoneOffset
import java.util.TreeMap

/** Step samples as text, one file per UTC month: `{"v":1,"samples":{"<windowStart>":[steps,activeMinutes]}}`. */
object StepMonths {

    private val FORMAT = java.time.format.DateTimeFormatter.ofPattern("yyyy-MM")

    fun monthOf(windowStart: Long): String = FORMAT.format(Instant.ofEpochMilli(windowStart).atZone(ZoneOffset.UTC))

    fun path(folder: String, month: String) = "$folder/steps/$month.json"

    fun monthOfPath(folder: String, path: String): String? =
        Regex("^" + Regex.escape("$folder/steps/") + "(\\d{4}-\\d{2})\\.json$").find(path)?.groupValues?.get(1)

    fun parse(text: String?): Map<Long, Pair<Int, Int>> {
        if (text.isNullOrBlank()) return emptyMap()
        val samples = JSONObject(text).optJSONObject("samples") ?: return emptyMap()
        val out = TreeMap<Long, Pair<Int, Int>>()
        for (key in samples.keys()) {
            val value = samples.getJSONArray(key)
            out[key.toLong()] = value.getInt(0) to value.optInt(1, 0)
        }
        return out
    }

    /** Counters only grow, so the larger value of a window is the newer one. */
    fun merge(a: Map<Long, Pair<Int, Int>>, b: Map<Long, Pair<Int, Int>>): Map<Long, Pair<Int, Int>> {
        val out = TreeMap(a)
        for ((window, v) in b) {
            val have = out[window]
            out[window] = if (have == null) v else maxOf(have.first, v.first) to maxOf(have.second, v.second)
        }
        return out
    }

    fun format(samples: Map<Long, Pair<Int, Int>>): String {
        val json = JSONObject()
        val body = JSONObject()
        for ((window, v) in TreeMap(samples)) body.put(window.toString(), org.json.JSONArray().put(v.first).put(v.second))
        json.put("v", 1).put("samples", body)
        return json.toString()
    }
}
