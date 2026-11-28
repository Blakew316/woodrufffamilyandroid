package com.woodruff.watch

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** Google Drive, read only: listing the family's Movies and TV Shows, and each video's address for the player. */
object Drive {
    data class File(
        val id: String, val name: String, val mimeType: String, val size: Long, val created: String,
        val durationMs: Double?, val width: Int?, val height: Int?,
    ) {
        val isFolder get() = mimeType == "application/vnd.google-apps.folder"
        val isVideo: Boolean get() {
            if (mimeType.startsWith("video/")) return true
            return name.substringAfterLast('.', "").lowercase() in setOf("mp4", "m4v", "mov", "mkv", "avi", "ts", "m2ts", "webm", "wmv")
        }
    }

    private const val FIELDS = "nextPageToken,files(id,name,mimeType,size,createdTime,videoMediaMetadata(durationMillis,width,height))"

    fun mediaUrl(id: String) = "https://www.googleapis.com/drive/v3/files/$id?alt=media&supportsAllDrives=true"

    /** Every file matching [q], all pages; null when Drive couldn't be read. */
    suspend fun files(c: Context, q: String, fields: String = FIELDS, limit: Int? = null): List<File>? {
        val all = mutableListOf<File>()
        var page: String? = null
        do {
            val params = mutableListOf("q" to q, "fields" to fields, "pageSize" to (limit ?: 1000).coerceAtMost(1000).toString(),
                "supportsAllDrives" to "true", "includeItemsFromAllDrives" to "true", "corpora" to "allDrives")
            page?.let { params += "pageToken" to it }
            val url = "https://www.googleapis.com/drive/v3/files?" + params.joinToString("&") { "${it.first}=${URLEncoder.encode(it.second, "UTF-8")}" }
            val j = get(c, url) ?: return null
            val arr = j.optJSONArray("files")
            for (i in 0 until (arr?.length() ?: 0)) {
                val f = arr!!.getJSONObject(i)
                val m = f.optJSONObject("videoMediaMetadata")
                all += File(f.optString("id"), f.optString("name"), f.optString("mimeType"), f.optString("size").toLongOrNull() ?: 0,
                    f.optString("createdTime"), m?.optString("durationMillis")?.toDoubleOrNull(),
                    m?.optInt("width")?.takeIf { it > 0 }, m?.optInt("height")?.takeIf { it > 0 })
            }
            page = j.optString("nextPageToken", "").ifEmpty { null }
        } while (page != null && (limit == null || all.size < limit))
        return all
    }

    suspend fun children(c: Context, folder: String) = files(c, "${quoted(folder)} in parents and trashed = false")

    /** The folder called one of [names], at the top of My Drive first, then anywhere. */
    suspend fun findFolder(c: Context, names: List<String>): String? {
        val folder = "mimeType = 'application/vnd.google-apps.folder' and trashed = false"
        val tries = names.map { "$folder and name = ${quoted(it)} and 'root' in parents" } + names.map { "$folder and name = ${quoted(it)}" }
        for (t in tries) files(c, t, "files(id,name,mimeType)", 1)?.firstOrNull()?.let { return it.id }
        return null
    }

    /** A JSON answer from Drive, with the sign-in; asked once more with a new token when Google turns the old one down. */
    private suspend fun get(c: Context, url: String, retried: Boolean = false): JSONObject? {
        val token = Google.token(c) ?: return null
        val (code, text) = withContext(Dispatchers.IO) {
            val conn = URL(url).openConnection() as HttpURLConnection
            try {
                conn.connectTimeout = 15_000; conn.readTimeout = 30_000
                conn.setRequestProperty("Authorization", "Bearer $token")
                val code = conn.responseCode
                code to (if (code in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader()?.readText()
            } catch (e: Exception) {
                0 to null
            } finally {
                conn.disconnect()
            }
        }
        if (code == 401 && !retried) { Google.dropToken(); return get(c, url, true) }
        if (code != 200 || text == null) return null
        return runCatching { JSONObject(text) }.getOrNull()
    }

    private fun quoted(s: String) = "'" + s.replace("\\", "\\\\").replace("'", "\\'") + "'"
}

/** Posters, backdrops, stories, genres and ratings from The Movie Database. */
object Tmdb {
    data class Found(val poster: String?, val backdrop: String?, val overview: String?, val year: Int?,
                     val genres: List<String>, val rating: Double?)

    private val genreNames = mutableMapOf<Int, String>()

    private suspend fun fetch(url: String): JSONObject? = withContext(Dispatchers.IO) {
        val key = BuildConfig.TMDB_KEY
        if (key.isEmpty()) return@withContext null
        val bearer = key.startsWith("ey")
        val full = if (bearer) url else url + (if ('?' in url) "&" else "?") + "api_key=$key"
        val conn = URL(full).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 15_000; conn.readTimeout = 20_000
            if (bearer) conn.setRequestProperty("Authorization", "Bearer $key")
            if (conn.responseCode != 200) null else JSONObject(conn.inputStream.bufferedReader().readText())
        } catch (e: Exception) {
            null
        } finally {
            conn.disconnect()
        }
    }

    private suspend fun loadGenres() {
        if (genreNames.isNotEmpty()) return
        for (kind in listOf("movie", "tv")) {
            val arr = fetch("https://api.themoviedb.org/3/genre/$kind/list")?.optJSONArray("genres") ?: continue
            for (i in 0 until arr.length()) arr.getJSONObject(i).let { genreNames[it.optInt("id")] = it.optString("name") }
        }
    }

    suspend fun lookUp(t: Title): Found? {
        loadGenres()
        val movie = t.kind == "movie"
        var url = "https://api.themoviedb.org/3/search/${if (movie) "movie" else "tv"}?include_adult=false&query=${URLEncoder.encode(t.title, "UTF-8")}"
        t.year?.let { url += "&${if (movie) "year" else "first_air_date_year"}=$it" }
        val first = fetch(url)?.optJSONArray("results")?.optJSONObject(0) ?: return null
        val date = first.optString("release_date").ifEmpty { first.optString("first_air_date") }
        val ids = first.optJSONArray("genre_ids")
        val genres = (0 until (ids?.length() ?: 0)).mapNotNull { genreNames[ids!!.optInt(it)] }
            .map { it.replace("Science Fiction", "Sci-Fi").replace("Sci-Fi & Fantasy", "Sci-Fi") }
        return Found(
            first.optString("poster_path").takeIf { it.startsWith("/") }?.let { "https://image.tmdb.org/t/p/w342$it" },
            first.optString("backdrop_path").takeIf { it.startsWith("/") }?.let { "https://image.tmdb.org/t/p/w1280$it" },
            first.optString("overview").ifEmpty { null },
            date.take(4).toIntOrNull(),
            genres,
            first.optDouble("vote_average").takeIf { !it.isNaN() && it > 0 },
        )
    }
}
