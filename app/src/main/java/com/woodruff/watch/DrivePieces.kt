package com.woodruff.watch

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.HttpUtil
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.TransferListener
import java.io.IOException

/**
 * How much of a Drive film Google is asked for at a time: [first] bytes at a new spot, twice as many each time the
 * read carries straight on, up to [most]. The Google TVs' numbers (their player/DriveRanges.kt), and the other apps'.
 */
internal data class DrivePieces(val first: Long, val most: Long) {
    /** The piece after one of [previous] bytes (0: the first at a new spot). */
    fun next(previous: Long): Long = if (previous <= 0) first else minOf(previous * 2, most)

    companion object {
        private const val MB = 1024L * 1024

        /** 8 MB at a start or a seek (usually one request), doubling to 64 MB while the film plays straight on. */
        val FILMS = DrivePieces(8 * MB, 64 * MB)
    }
}

/** What one film asked of Google Drive and what came, for the tablet's log as the film closes. */
internal class DriveTally {
    var requests = 0; private set
    var asked = 0L; private set
    var most = 0L; private set
    var received = 0L; private set

    @Synchronized fun requested(bytes: Long) { requests++; asked += bytes; if (bytes > most) most = bytes }
    @Synchronized fun received(bytes: Long) { received += bytes }

    @Synchronized fun line(): String =
        "asked Google $requests times for ${mb(asked)} in all (the most in one: ${mb(most)}), and was sent ${mb(received)}"

    private fun mb(bytes: Long) = "${(bytes + 512 * 1024) / (1024 * 1024)} MB"
}

/** True for a file's bytes on Google Drive (`…/drive/v3/files/<id>?alt=media`): what must be asked for in pieces. */
internal fun isDriveFile(host: String?, path: String?): Boolean =
    host == "www.googleapis.com" && path?.startsWith("/drive/v3/files/") == true

/**
 * [upstream] with the Google sign-in of the moment on every request. Each piece of a film is a request of its own, so
 * a sign-in that lasts an hour never runs out part-way through a film: the one a film opened with used to be sent
 * with every request until Google turned it away.
 */
@UnstableApi
internal fun signedDrive(upstream: DataSource.Factory, token: () -> String?): DataSource.Factory =
    ResolvingDataSource.Factory(upstream) { spec ->
        if (!isDriveFile(spec.uri.host, spec.uri.path)) return@Factory spec
        val now = token() ?: throw IOException("Google's sign-in couldn't be renewed")
        spec.withAdditionalHeaders(mapOf("Authorization" to "Bearer $now"))
    }

/** [upstream] for the player, with every request for a Drive film made in pieces that name their end ([BoundedDriveSource]). */
@UnstableApi
internal fun boundedDrive(upstream: DataSource.Factory, pieces: DrivePieces = DrivePieces.FILMS, tally: DriveTally? = null): DataSource.Factory =
    DataSource.Factory { BoundedDriveSource(upstream.createDataSource(), pieces, tally) }

/**
 * Google Drive asked for its films in pieces, never "from here to the end".
 *
 * The player opens a film with no length ("everything from this byte on"), so each start, seek and try again went to
 * Google as `Range: bytes=<spot>-` (from the first byte, the whole file), and was hung up on a few megabytes later.
 * Google counts its daily download allowance by what is asked for: each of those was the rest of a 50-80 GB film, the
 * allowance is the whole family's, and when it is used up no device plays anything for up to a day
 * ("downloadQuotaExceeded"). Here each request names its end: [DrivePieces.first] bytes at a new spot, then twice as
 * many each time the read carries straight on, up to [DrivePieces.most]. The next piece is asked for only when the
 * player reads past the last one, never ahead of it.
 *
 * The player sees what [upstream] alone would show it: [open] returns the length asked for, or the rest of the file
 * (its size is in Google's first answer), [read] goes on from piece to piece to that end. Errors come up as they are,
 * so the player's own tries again work as before (a new open starts with a small piece). An answer that stops before
 * its first byte, the file going on, is a dropped connection, never the film's end.
 *
 * Passed straight on: anything not on Drive, a request that names its end within the first piece already, and a
 * Drive answer that ignores the range (it sends the whole file: taken as it comes, in one). The Google TVs' reader
 * (BoundedDriveSource in their player/DriveRanges.kt), without the places it keeps open.
 */
@UnstableApi
internal class BoundedDriveSource(
    private val upstream: DataSource,
    private val pieces: DrivePieces = DrivePieces.FILMS,
    private val tally: DriveTally? = null,
) : DataSource {
    private var spec: DataSpec? = null
    /** The request goes to [upstream] as it is. */
    private var through = false
    /** The next byte the player gets. */
    private var at = 0L
    /** One past the last byte wanted: the request's own end, else the file's once Google has said its size. */
    private var end = NO_LENGTH
    /** The whole file's size, from Google's first answer. */
    private var size = NO_LENGTH
    /** The size the last piece was asked at (before the file's end cut it short). */
    private var nominal = 0L
    private var pieceEnd = 0L
    private var pieceRead = 0L
    private var pieceOpen = false

    override fun addTransferListener(transferListener: TransferListener) = upstream.addTransferListener(transferListener)

    override fun open(dataSpec: DataSpec): Long {
        spec = dataSpec
        pieceOpen = false
        val drive = isDriveFile(dataSpec.uri.host, dataSpec.uri.path)
        through = !drive || (dataSpec.length != NO_LENGTH && dataSpec.length <= pieces.first)
        if (through) return passOn(dataSpec, drive)
        at = dataSpec.position
        end = if (dataSpec.length == NO_LENGTH) NO_LENGTH else dataSpec.position + dataSpec.length
        size = NO_LENGTH
        nominal = 0
        openPiece()
        if (size == NO_LENGTH) {
            // Drive ignored the range and sends the whole file whatever is asked: the request is taken as the player
            // made it, in one (a piece's answer would stop at the piece's length, and pass for the film's end).
            closePiece()
            through = true
            return passOn(dataSpec, drive)
        }
        return if (dataSpec.length != NO_LENGTH) dataSpec.length else maxOf(0L, size - dataSpec.position)
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (through) {
            val n = upstream.read(buffer, offset, length)
            if (n > 0) tally?.received(n.toLong())
            return n
        }
        while (true) {
            if (end != NO_LENGTH && at >= end) return C.RESULT_END_OF_INPUT
            if (pieceOpen && at >= pieceEnd) closePiece()
            if (!pieceOpen) {
                openPiece()
                continue // its answer may say the file ends here
            }
            val want = minOf(length.toLong(), pieceEnd - at).toInt()
            val n = upstream.read(buffer, offset, want)
            if (n == C.RESULT_END_OF_INPUT) {
                // The piece ended early. With some of it read, the connection ended cleanly part-way: carried on from
                // here with a new piece. With none, the file going on, it's a dropped connection: the player asks
                // again; it is never taken for the film's end.
                val nothing = pieceRead == 0L
                closePiece()
                if (nothing) throw endedEarly()
                continue
            }
            at += n
            pieceRead += n
            return n
        }
    }

    override fun getUri(): Uri? = if (spec == null) null else upstream.uri ?: spec?.uri

    override fun getResponseHeaders(): Map<String, List<String>> = if (spec == null) emptyMap() else upstream.responseHeaders

    override fun close() {
        if (pieceOpen) closePiece() else upstream.close()
        spec = null
        through = false
    }

    /** The whole request to [upstream] as it is (counted as one, when it's Drive's). */
    private fun passOn(dataSpec: DataSpec, drive: Boolean): Long {
        val length = upstream.open(dataSpec)
        if (drive) tally?.requested(maxOf(0L, if (dataSpec.length != NO_LENGTH) dataSpec.length else length))
        return length
    }

    /** Asks for the next piece, from [at]: the first at a new spot, then twice the last, never past [end]. */
    private fun openPiece() {
        val s = checkNotNull(spec)
        nominal = pieces.next(nominal)
        val length = if (end == NO_LENGTH) nominal else minOf(nominal, end - at)
        pieceEnd = at + length
        pieceRead = 0
        try {
            upstream.open(s.subrange(at - s.position, length))
        } catch (e: IOException) {
            tally?.requested(length)
            runCatching { upstream.close() }
            throw e
        }
        pieceOpen = true
        if (size == NO_LENGTH) {
            size = documentSize(upstream.responseHeaders)
            if (size != NO_LENGTH) end = if (end == NO_LENGTH) size else minOf(end, size)
        }
        if (end != NO_LENGTH) pieceEnd = minOf(pieceEnd, maxOf(at, end))
        tally?.requested(pieceEnd - at)
    }

    private fun closePiece() {
        if (!pieceOpen) return
        pieceOpen = false
        tally?.received(pieceRead)
        pieceRead = 0
        upstream.close()
    }

    private fun endedEarly() = HttpDataSource.HttpDataSourceException(
        "Google Drive's answer ended early", checkNotNull(spec),
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED, HttpDataSource.HttpDataSourceException.TYPE_READ,
    )

    private companion object {
        const val NO_LENGTH = C.LENGTH_UNSET.toLong()
    }
}

/** The whole file's size in an answer's Content-Range ("bytes 0-99/12345"); C.LENGTH_UNSET when it doesn't say. */
@UnstableApi
internal fun documentSize(headers: Map<String, List<String>>): Long =
    headers.entries.firstOrNull { it.key?.equals("Content-Range", ignoreCase = true) == true }?.value?.firstOrNull()
        ?.let(HttpUtil::getDocumentSize) ?: C.LENGTH_UNSET.toLong()

/**
 * Google's own word for turning a request down, when [error] is that (its answer was a 403 or a 429): the answer's
 * number and its "reason" ("downloadQuotaExceeded", "userRateLimitExceeded"…); null for any other trouble.
 */
@UnstableApi
internal fun driveRefusal(error: Throwable?): Pair<Int, String?>? {
    var e = error
    repeat(8) {
        val http = e as? HttpDataSource.InvalidResponseCodeException
        if (http != null) {
            if (http.responseCode != 403 && http.responseCode != 429) return null
            val reason = Regex(""""reason"\s*:\s*"([^"]+)"""").find(String(http.responseBody, Charsets.UTF_8))?.groupValues?.get(1)
            return http.responseCode to reason
        }
        e = e?.cause ?: return null
    }
    return null
}

/** Google's daily download allowance used up: asking again only uses more of it, and it clears by itself within a day. */
internal fun isDailyLimit(http: Int, reason: String?): Boolean =
    http == 403 && reason != null && (reason.contains("quota", ignoreCase = true) || reason.contains("dailyLimit", ignoreCase = true))

internal const val DAILY_LIMIT = "Google Drive won’t send this film right now (its daily limit). It usually clears within a day."
