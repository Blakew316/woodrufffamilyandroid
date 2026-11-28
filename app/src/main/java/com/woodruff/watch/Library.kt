package com.woodruff.watch

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Calendar
import kotlin.random.Random

/** A film or a show. */
data class Title(
    val id: String,               // its Drive file (a loose film) or folder
    val kind: String,             // "movie" or "show"
    val name: String,             // as named in Drive
    val title: String,
    val year: Int?,
    val file: String?,            // a film's video
    val added: String,            // createdTime, for Recently Added
    val poster: String? = null,
    val backdrop: String? = null,
    val overview: String? = null,
    val genres: List<String> = emptyList(),
    val rating: Double? = null,
    val looked: Boolean = false,  // TMDB has been asked
    val durationMs: Double? = null,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id); put("kind", kind); put("name", name); put("title", title); year?.let { put("year", it) }
        file?.let { put("file", it) }; put("added", added); poster?.let { put("poster", it) }; backdrop?.let { put("backdrop", it) }
        overview?.let { put("overview", it) }; put("genres", JSONArray(genres)); rating?.let { put("rating", it) }
        put("looked", looked); durationMs?.let { put("durationMs", it) }
    }

    companion object {
        fun from(j: JSONObject) = Title(
            j.optString("id"), j.optString("kind"), j.optString("name"), j.optString("title"),
            if (j.has("year")) j.optInt("year") else null, j.optString("file").ifEmpty { null }, j.optString("added"),
            j.optString("poster").ifEmpty { null }, j.optString("backdrop").ifEmpty { null }, j.optString("overview").ifEmpty { null },
            j.optJSONArray("genres")?.let { a -> (0 until a.length()).map { a.optString(it) } } ?: emptyList(),
            if (j.has("rating")) j.optDouble("rating") else null, j.optBoolean("looked"),
            if (j.has("durationMs")) j.optDouble("durationMs") else null,
        )
    }
}

data class Episode(val file: String, val season: Int, val number: Int?, val label: String, val durationMs: Double?)

data class LibraryState(val movies: List<Title> = emptyList(), val shows: List<Title> = emptyList(),
                        val busy: Boolean = false, val problem: String? = null, val loaded: Boolean = false)

/** The family's Movies and TV Shows folders in Google Drive, kept on the tablet so the page opens with them at once. */
object Library {
    private val _state = MutableStateFlow(LibraryState())
    val state: StateFlow<LibraryState> = _state
    private var file: File? = null

    fun title(id: String?): Title? = _state.value.let { s -> s.movies.firstOrNull { it.id == id } ?: s.shows.firstOrNull { it.id == id } }

    fun load(c: Context) {
        if (file != null) return
        val f = File(c.filesDir, "library.json")
        file = f
        runCatching {
            val j = JSONObject(f.readText())
            fun list(k: String) = j.optJSONArray(k)?.let { a -> (0 until a.length()).map { Title.from(a.getJSONObject(it)) } } ?: emptyList()
            _state.value = LibraryState(list("movies"), list("shows"), loaded = true)
        }
    }

    private fun store() {
        val s = _state.value
        runCatching {
            file?.writeText(JSONObject().put("movies", JSONArray(s.movies.map { it.toJson() })).put("shows", JSONArray(s.shows.map { it.toJson() })).toString())
        }
    }

    /** Both folders read again, then posters and the rest from TMDB for titles not yet looked up. */
    suspend fun refresh(c: Context) {
        if (_state.value.busy) return
        _state.value = _state.value.copy(busy = true, problem = null)
        val moviesID = Drive.findFolder(c, listOf("Movies", "Movie", "Films"))
        val showsID = Drive.findFolder(c, listOf("TV Shows", "TV shows", "TV", "Shows", "Series"))
        if (moviesID == null && showsID == null) {
            _state.value = _state.value.copy(busy = false, loaded = true,
                problem = if (Google.token(c) == null) "Sign in again to read Google Drive." else "No “Movies” or “TV Shows” folder in this Google Drive.")
            return
        }
        val movies = moviesID?.let { readMovies(c, it) }
        val shows = showsID?.let { readShows(c, it) }
        if ((moviesID != null && movies == null) || (showsID != null && shows == null)) {
            _state.value = _state.value.copy(busy = false, loaded = true, problem = "Couldn't read Google Drive. Check the connection.")
            return
        }
        // What TMDB said before is kept for titles that didn't change.
        val old = (_state.value.movies + _state.value.shows).associateBy { it.id }
        fun keep(t: Title): Title {
            val o = old[t.id] ?: return t
            if (o.name != t.name) return t
            return t.copy(poster = o.poster, backdrop = o.backdrop, overview = o.overview, genres = o.genres, rating = o.rating,
                looked = o.looked, year = t.year ?: o.year)
        }
        fun sort(l: List<Title>) = l.map(::keep).sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.title })
        _state.value = LibraryState(sort(movies ?: emptyList()), sort(shows ?: emptyList()), loaded = true)
        store()
        fillFromTmdb()
    }

    /** Each loose video a film; each folder a film (its biggest video). */
    private suspend fun readMovies(c: Context, folder: String): List<Title>? = coroutineScope {
        val list = Drive.children(c, folder) ?: return@coroutineScope null
        val loose = list.filter { it.isVideo }.map { f ->
            val n = Names.parse(f.name, true)
            Title(f.id, "movie", f.name, n.first, n.second, f.id, f.created, durationMs = f.durationMs)
        }
        val gate = Semaphore(6)
        val folders = list.filter { it.isFolder }.map { f ->
            async {
                gate.withPermit {
                    val v = Drive.children(c, f.id)?.filter { it.isVideo }?.maxByOrNull { it.size } ?: return@withPermit null
                    val n = Names.parse(f.name, false)
                    Title(f.id, "movie", f.name, n.first, n.second, v.id, f.created, durationMs = v.durationMs)
                }
            }
        }.awaitAll().filterNotNull()
        loose + folders
    }

    private suspend fun readShows(c: Context, folder: String): List<Title>? {
        val list = Drive.children(c, folder) ?: return null
        return list.filter { it.isFolder }.map { f ->
            val n = Names.parse(f.name, false)
            Title(f.id, "show", f.name, n.first, n.second, null, f.created)
        }
    }

    /** A show's episodes: its season folders' videos (or its own, as season 1), in order. */
    suspend fun episodes(c: Context, show: Title): List<Episode>? = coroutineScope {
        val top = Drive.children(c, show.id) ?: return@coroutineScope null
        val out = top.filter { it.isVideo }.map { episode(it, null) }.toMutableList()
        out += top.filter { it.isFolder }.map { s ->
            async { Drive.children(c, s.id)?.filter { it.isVideo }?.map { episode(it, Names.seasonNumber(s.name)) } ?: emptyList() }
        }.awaitAll().flatten()
        out.sortedWith(compareBy({ it.season }, { it.number ?: 999 }, { it.label }))
    }

    private fun episode(f: Drive.File, season: Int?): Episode {
        val code = Names.episodeCode(f.name)
        var name = f.name.substringBeforeLast('.')
        Regex("[Ss]\\d{1,2}[ ._-]?[Ee]\\d{1,3}").find(name)?.let { name = name.substring(it.range.last + 1) }
        name = name.replace(Regex("[._]"), " ")
        Regex("\\b(2160p|1080p|720p|480p|4k|bluray|web-?dl|webrip|hdtv|x264|x265|hevc|h264|h265|hdr|10bit)\\b.*", RegexOption.IGNORE_CASE)
            .find(name)?.let { name = name.substring(0, it.range.first) }
        name = name.trim(' ', '-')
        val number = code?.second
        val label = when {
            number != null && name.isEmpty() -> "Episode $number"
            number != null -> "$number. $name"
            else -> Names.parse(f.name, true).first
        }
        return Episode(f.id, code?.first ?: season ?: 1, number, label, f.durationMs)
    }

    // MARK: TMDB

    private var filling = false

    private suspend fun fillFromTmdb() {
        if (filling || BuildConfig.TMDB_KEY.isEmpty()) return
        filling = true
        val todo = (_state.value.movies + _state.value.shows).filter { !it.looked }
        val gate = Semaphore(6)
        coroutineScope {
            todo.chunked(24).forEach { group ->
                group.map { t -> async(Dispatchers.IO) { gate.withPermit { t.id to Tmdb.lookUp(t) } } }.awaitAll().forEach { (id, f) ->
                    update(id) { e ->
                        if (f == null) e.copy(looked = true)
                        else e.copy(looked = true, poster = f.poster, backdrop = f.backdrop, overview = f.overview,
                            year = e.year ?: f.year, genres = f.genres, rating = f.rating)
                    }
                }
                // Shown as they come, a few dozen at a time (not one redraw per poster).
                store()
            }
        }
        filling = false
    }

    private fun update(id: String, change: (Title) -> Title) {
        val s = _state.value
        _state.value = s.copy(movies = s.movies.map { if (it.id == id) change(it) else it }, shows = s.shows.map { if (it.id == id) change(it) else it })
    }
}

/** Reading a title and year out of a file or folder name ("The.Matrix.1999.1080p.BluRay.mkv" → "The Matrix", 1999). */
object Names {
    fun parse(raw: String, stripExtension: Boolean): Pair<String, Int?> {
        var s = if (stripExtension && '.' in raw) raw.substringBeforeLast('.') else raw
        s = s.replace(Regex("[._]"), " ")
        var year: Int? = null
        Regex("[(\\[]?(19|20)\\d{2}[)\\]]?").find(s)?.let { m ->
            year = m.value.filter { it.isDigit() }.toIntOrNull()
            if (m.range.first > 0) s = s.substring(0, m.range.first)
        }
        Regex("\\b(2160p|1080p|720p|480p|4k|uhd|bluray|blu-ray|brrip|bdrip|web-?dl|webrip|hdtv|dvdrip|remux|x264|x265|hevc|h264|h265|hdr|10bit)\\b",
            RegexOption.IGNORE_CASE).find(s)?.let { if (it.range.first > 0) s = s.substring(0, it.range.first) }
        Regex("\\bS\\d{1,2}E\\d{1,3}\\b.*", RegexOption.IGNORE_CASE).find(s)?.let { if (it.range.first > 0) s = s.substring(0, it.range.first) }
        s = s.replace(Regex("\\s+"), " ").trim(' ', '-')
        return (s.ifEmpty { raw }) to year
    }

    fun seasonNumber(name: String): Int? =
        Regex("(?i)(season|series|s)\\s*0*(\\d{1,2})").find(name)?.groupValues?.get(2)?.toIntOrNull()
            ?: if (name.trim().lowercase().startsWith("special")) 0 else Regex("\\d{1,2}").find(name)?.value?.toIntOrNull()

    fun episodeCode(name: String): Pair<Int, Int>? =
        Regex("[Ss](\\d{1,2})[ ._-]?[Ee](\\d{1,3})").find(name)?.let { it.groupValues[1].toInt() to it.groupValues[2].toInt() }
            ?: Regex("\\b(\\d{1,2})x(\\d{2})\\b").find(name)?.let { it.groupValues[1].toInt() to it.groupValues[2].toInt() }
}

/** Where each video got to, kept on the tablet: Continue Watching and the bars under posters and episodes. */
object Progress {
    data class Spot(val pos: Double, val dur: Double, val at: Long, val titleID: String, val label: String)

    private fun prefs(c: Context) = c.getSharedPreferences("progress", Context.MODE_PRIVATE)

    fun spot(c: Context, file: String): Spot? = prefs(c).getString(file, null)?.let {
        runCatching { JSONObject(it) }.getOrNull()?.let { j ->
            Spot(j.optDouble("pos"), j.optDouble("dur"), j.optLong("at"), j.optString("titleID"), j.optString("label"))
        }
    }

    fun save(c: Context, file: String, pos: Double, dur: Double, titleID: String, label: String) {
        // Near the end: it's finished, and leaves Continue Watching.
        if (dur > 0 && pos > dur * 0.95) { forget(c, file); return }
        if (pos < 30) return
        prefs(c).edit().putString(file, JSONObject().put("pos", pos).put("dur", dur).put("at", System.currentTimeMillis())
            .put("titleID", titleID).put("label", label).toString()).apply()
    }

    fun forget(c: Context, file: String) { prefs(c).edit().remove(file).apply() }

    /** Most recent first, one per title. */
    fun continueWatching(c: Context): List<Pair<String, Spot>> {
        val seen = mutableSetOf<String>()
        return prefs(c).all.keys.mapNotNull { k -> spot(c, k)?.let { k to it } }
            .sortedByDescending { it.second.at }
            .filter { seen.add(it.second.titleID) }
    }
}

/** The Watch page's rows, as Woodruff's iPad has them (WatchRows.swift). */
object Rows {
    private const val minRow = 6
    private const val genreRows = 8

    /** The banner's titles: five with a picture, well rated when there are enough, the same all day. */
    fun featured(titles: List<Title>, section: String): List<Title> {
        var pool = titles.filter { it.backdrop != null }
        val good = pool.filter { (it.rating ?: 0.0) >= 6.5 }
        if (good.size >= 5) pool = good
        val cal = Calendar.getInstance()
        val day = cal.get(Calendar.YEAR) * 1000 + cal.get(Calendar.DAY_OF_YEAR)
        return pool.shuffled(Random(day * 31L + if (section == "shows") 7 else 3)).take(5)
    }

    /** The rows under Continue Watching: Recently Added, Top Rated, then genres; [shown] are titles already above. */
    fun rows(titles: List<Title>, shown: Set<String> = emptySet()): List<Pair<String, List<Title>>> {
        val size = minOf(20, maxOf(minRow + 2, titles.size / 6))
        val used = shown.toMutableSet()
        fun claim(candidates: List<Title>): List<Title> {
            val out = mutableListOf<Title>()
            for (t in candidates) { if (out.size >= size) break; if (used.add(t.id)) out += t }
            return out
        }
        val recent = claim(titles.sortedByDescending { it.added })
        val top = claim(titles.filter { it.rating != null }.sortedByDescending { it.rating })
        if (top.size < minRow) top.forEach { used.remove(it.id) }
        val out = mutableListOf<Pair<String, List<Title>>>()
        if (recent.isNotEmpty()) out += "Recently Added" to recent
        if (top.size >= minRow) out += "Top Rated" to top
        out += genres(titles.filter { it.id !in used }, size)
        return out
    }

    private fun genres(titles: List<Title>, size: Int): List<Pair<String, List<Title>>> {
        val count = mutableMapOf<String, Int>()
        titles.forEach { t -> t.genres.forEach { count[it] = (count[it] ?: 0) + 1 } }
        var list = count.entries.sortedWith(compareBy<Map.Entry<String, Int>> { -it.value }.thenBy { it.key }).map { it.key }.take(genreRows)
        while (list.isNotEmpty()) {
            val rows = draft(titles, list, size)
            val short = rows.filter { it.second.size < minRow }.map { it.first }.toSet()
            if (short.isEmpty()) return rows
            list = list.filter { it !in short }
        }
        return emptyList()
    }

    /** The genres take turns picking their next title (their own first, then the best rated); each row best first. */
    private fun draft(titles: List<Title>, genres: List<String>, size: Int): List<Pair<String, List<Title>>> {
        val pools = genres.map { g ->
            titles.filter { g in it.genres }.sortedWith(compareBy<Title> { if (it.genres.firstOrNull() == g) 0 else 1 }.thenByDescending { it.rating ?: 0.0 })
        }
        val rows = genres.map { mutableListOf<Title>() }
        val next = IntArray(genres.size)
        val taken = mutableSetOf<String>()
        var picked = true
        while (picked) {
            picked = false
            for (r in genres.indices) {
                if (rows[r].size >= size) continue
                while (next[r] < pools[r].size && pools[r][next[r]].id in taken) next[r]++
                if (next[r] >= pools[r].size) continue
                val t = pools[r][next[r]]
                taken += t.id; rows[r] += t; next[r]++
                picked = true
            }
        }
        return genres.indices.map { genres[it] to rows[it].sortedByDescending { t -> t.rating ?: 0.0 } }
    }
}
