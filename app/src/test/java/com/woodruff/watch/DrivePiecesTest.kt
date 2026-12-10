package com.woodruff.watch

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import java.io.File
import java.io.IOException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * What the tablet asks of Google Drive for a film, counted request by request against a stand-in for Google. The rule
 * these hold: no request for a film ever goes to Google without naming its end, and none names more than 64 MB.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class DrivePiecesTest {
    private val film = Uri.parse(Drive.mediaUrl("abc"))
    private val small = DrivePieces(first = 8 * KB, most = 64 * KB)

    private fun spec(position: Long = 0, length: Long = UNSET) =
        DataSpec.Builder().setUri(film).setPosition(position).setLength(length).build()

    /** Reads [source] to its end (or [most] bytes), in reads of [step]. */
    private fun drain(source: DataSource, most: Long = Long.MAX_VALUE, step: Int = 3000): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(step)
        while (out.size() < most) {
            val n = source.read(buffer, 0, minOf(step.toLong(), most - out.size()).toInt())
            if (n == C.RESULT_END_OF_INPUT) break
            out.write(buffer, 0, n)
        }
        return out.toByteArray()
    }

    @Test fun `a film played straight through is asked for in pieces that double, each naming its end`() {
        val google = StandIn(size = 300 * KB)
        val tally = DriveTally()
        val source = BoundedDriveSource(google, small, tally)
        assertEquals("the player is told the rest of the file", 300 * KB, source.open(spec()))
        assertEquals("only the first piece is asked for until the player reads past it", 1, google.asks.size)
        val got = drain(source)
        source.close()
        assertArrayEquals(google.bytes(0, 300 * KB), got)
        assertEquals(listOf(8 * KB, 16 * KB, 32 * KB, 64 * KB, 64 * KB, 64 * KB, 52 * KB), google.asks.map { it.length })
        assertEquals(listOf(0L, 8 * KB, 24 * KB, 56 * KB, 120 * KB, 184 * KB, 248 * KB), google.asks.map { it.position })
        assertEquals(7, tally.requests)
        assertEquals(300 * KB, tally.asked)
        assertEquals(300 * KB, tally.received)
        assertEquals(64 * KB, tally.most)
    }

    @Test fun `with the real sizes no request names more than 64 MB and the first is 8 MB`() {
        val google = StandIn(size = 400 * MB)
        val source = BoundedDriveSource(google) // DrivePieces.FILMS
        source.open(spec())
        val buffer = ByteArray(1 shl 20)
        var read = 0L
        while (read < 200 * MB) read += source.read(buffer, 0, buffer.size)
        source.close()
        assertEquals(listOf(8 * MB, 16 * MB, 32 * MB, 64 * MB, 64 * MB, 64 * MB), google.asks.map { it.length })
        assertTrue(google.asks.all { it.length != UNSET && it.length <= 64 * MB })
    }

    @Test fun `a skip starts with a small piece again, from where the player went`() {
        val google = StandIn(size = 300 * KB)
        val source = BoundedDriveSource(google, small)
        source.open(spec())
        drain(source, most = 40 * KB) // 8, 16, 32 asked
        source.close()
        assertEquals("the rest of the file from there", 100 * KB, source.open(spec(position = 200 * KB)))
        val got = drain(source, most = 20 * KB)
        source.close()
        assertArrayEquals(google.bytes(200 * KB, 20 * KB), got)
        assertEquals(listOf(8 * KB, 16 * KB, 32 * KB, 8 * KB, 16 * KB), google.asks.map { it.length })
        assertEquals(200 * KB, google.asks[3].position)
    }

    @Test fun `the last piece stops at the file's end, and a start near the end reads to it`() {
        val google = StandIn(size = 300 * KB)
        val source = BoundedDriveSource(google, small)
        assertEquals(5 * KB, source.open(spec(position = 295 * KB)))
        val got = drain(source)
        source.close()
        assertArrayEquals(google.bytes(295 * KB, 5 * KB), got)
        assertEquals("one request, and none after the file's end", 1, google.asks.size)
    }

    @Test fun `a request that names more than a piece is split, one within the first piece goes as it is`() {
        val google = StandIn(size = 300 * KB)
        val source = BoundedDriveSource(google, small)
        assertEquals(40 * KB, source.open(spec(position = 10 * KB, length = 40 * KB)))
        assertArrayEquals(google.bytes(10 * KB, 40 * KB), drain(source))
        source.close()
        assertEquals(listOf(8 * KB, 16 * KB, 16 * KB), google.asks.map { it.length })
        google.asks.clear()
        assertEquals(6 * KB, source.open(spec(position = 10 * KB, length = 6 * KB)))
        assertArrayEquals(google.bytes(10 * KB, 6 * KB), drain(source))
        source.close()
        assertEquals(listOf(6 * KB), google.asks.map { it.length })
    }

    @Test fun `an answer that ends part-way is carried on from there, nothing lost or sent twice`() {
        val google = StandIn(size = 300 * KB, endsAfter = 5 * KB)
        val source = BoundedDriveSource(google, small)
        source.open(spec())
        val got = drain(source, most = 30 * KB)
        source.close()
        assertArrayEquals(google.bytes(0, 30 * KB), got)
        assertTrue(google.asks.all { it.length != UNSET && it.length <= 64 * KB })
        assertEquals("each new request starts where the last one stopped", listOf(0L, 5 * KB, 10 * KB, 15 * KB, 20 * KB, 25 * KB), google.asks.map { it.position })
    }

    @Test fun `an answer that ends before its first byte is a dropped connection, never the film's end`() {
        val google = StandIn(size = 300 * KB)
        val source = BoundedDriveSource(google, small)
        source.open(spec())
        drain(source, most = 8 * KB)
        google.endsAfter = 0
        try {
            source.read(ByteArray(100), 0, 100)
            fail("the film's end was reported in the middle of the film")
        } catch (e: HttpDataSource.HttpDataSourceException) {
            assertEquals(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED, e.reason)
        }
    }

    @Test fun `a Drive answer that ignores the range is taken as the player asked, whole`() {
        val google = StandIn(size = 300 * KB, ignoresRanges = true)
        val source = BoundedDriveSource(google, small)
        source.open(spec())
        assertArrayEquals(google.bytes(0, 300 * KB), drain(source))
        source.close()
    }

    @Test fun `anything not on Drive passes straight on`() {
        val google = StandIn(size = 300 * KB)
        val source = BoundedDriveSource(google, small)
        source.open(DataSpec.Builder().setUri(Uri.parse("https://image.tmdb.org/t/p/w500/x.jpg")).build())
        assertEquals(listOf(UNSET), google.asks.map { it.length })
    }

    @Test fun `Google's refusal comes up as it is, and the request is counted`() {
        val google = StandIn(size = 300 * KB)
        val tally = DriveTally()
        val source = BoundedDriveSource(google, small, tally)
        google.refuses = QUOTA
        try {
            source.open(spec())
            fail("Google's refusal was swallowed")
        } catch (e: HttpDataSource.InvalidResponseCodeException) {
            val refusal = driveRefusal(PlaybackException("x", IOException(e), PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS))
            assertEquals(403 to "downloadQuotaExceeded", refusal)
            assertTrue(isDailyLimit(refusal!!.first, refusal.second))
        }
        assertEquals(1, tally.requests)
        assertEquals(8 * KB, tally.asked)
    }

    @Test fun `only the daily allowance closes the film, a busy moment or a sign-in turned away does not`() {
        assertTrue(isDailyLimit(403, "downloadQuotaExceeded"))
        assertTrue(isDailyLimit(403, "dailyLimitExceeded"))
        assertFalse(isDailyLimit(403, "userRateLimitExceeded"))
        assertFalse(isDailyLimit(429, "rateLimitExceeded"))
        assertFalse(isDailyLimit(403, null))
        assertNull(driveRefusal(IOException("the Wi-Fi went")))
    }

    @Test fun `every piece carries the sign-in of the moment`() {
        val google = StandIn(size = 300 * KB)
        var now = "first"
        val factory = boundedDrive(signedDrive({ google }) { now }, small)
        val source = factory.createDataSource()
        source.open(spec())
        drain(source, most = 8 * KB)
        now = "second" // the hour is up: the next piece is asked with the new one
        drain(source, most = 8 * KB)
        source.close()
        assertEquals(listOf("Bearer first", "Bearer second"), google.asks.map { it.httpRequestHeaders["Authorization"] })
    }

    @Test fun `no sign-in to be had fails the request, it is not sent without one`() {
        val google = StandIn(size = 300 * KB)
        val source = boundedDrive(signedDrive({ google }) { null }, small).createDataSource()
        try {
            source.open(spec())
            fail("asked Google with no sign-in")
        } catch (e: IOException) {
            assertTrue(google.asks.isEmpty())
        }
    }

    /**
     * The tripwire. A new screen or tool that reads a film's bytes from Drive some other way would bring the old fault
     * back for every device in the house, so the Drive address may be named only where its requests are bounded:
     * a file added to this list needs its own count of what it asks Google first.
     */
    @Test fun `only the bounded reader's files name Drive's address for a file's bytes`() {
        val sources = generateSequence(File("").absoluteFile) { it.parentFile }
            .map { File(it, "app/src/main/java") }.first { it.isDirectory }
        val allowed = setOf("Drive.kt", "DrivePieces.kt", "PlayerActivity.kt")
        val naming = sources.walkTopDown().filter { it.isFile && it.extension == "kt" }
            .filter { f -> f.readText().let { "alt=media" in it || "mediaUrl(" in it } }.map { it.name }.toSet()
        assertEquals("a file outside the bounded reader asks Drive for a file's bytes", emptySet<String>(), naming - allowed)
        val player = File(sources, "com/woodruff/watch/PlayerActivity.kt").readText()
        assertTrue("the player's films go through boundedDrive", "DefaultMediaSourceFactory(drive)" in player && "boundedDrive(signedDrive(" in player)
    }

    /** Google for the test: any range of a [size]-byte file whose byte at i is a known value; every request is kept. */
    private class StandIn(val size: Long, var endsAfter: Long = -1, val ignoresRanges: Boolean = false) : DataSource {
        val asks = mutableListOf<DataSpec>()
        var refuses: ByteArray? = null
        private var open: DataSpec? = null
        private var at = 0L
        private var left = 0L
        private var headers = emptyMap<String, List<String>>()

        fun bytes(from: Long, count: Long) = ByteArray(count.toInt()) { value(from + it) }
        private fun value(i: Long) = ((i * 31 + (i shr 9)) and 0xFF).toByte()

        override fun addTransferListener(transferListener: TransferListener) = Unit

        override fun open(dataSpec: DataSpec): Long {
            asks += dataSpec
            refuses?.let { throw HttpDataSource.InvalidResponseCodeException(403, "Forbidden", null, emptyMap(), dataSpec, it) }
            open = dataSpec
            at = dataSpec.position
            val whole = size - dataSpec.position
            val sends = if (dataSpec.length == UNSET) whole else minOf(dataSpec.length, whole)
            left = if (endsAfter >= 0) minOf(sends, endsAfter) else sends
            headers = if (ignoresRanges) emptyMap()
                else mapOf("content-range" to listOf("bytes ${dataSpec.position}-${dataSpec.position + sends - 1}/$size"))
            return if (dataSpec.length != UNSET) dataSpec.length else whole
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (left <= 0) return C.RESULT_END_OF_INPUT
            val n = minOf(length.toLong(), left).toInt()
            for (i in 0 until n) buffer[offset + i] = value(at + i)
            at += n
            left -= n
            return n
        }

        override fun getUri(): Uri? = open?.uri
        override fun getResponseHeaders() = headers
        override fun close() { open = null }
    }

    private companion object {
        const val KB = 1024L
        const val MB = 1024L * 1024
        const val UNSET = C.LENGTH_UNSET.toLong()
        val QUOTA = """{"error":{"code":403,"message":"The download quota for this file has been exceeded.","errors":[{"domain":"usageLimits","reason":"downloadQuotaExceeded"}]}}""".toByteArray()
    }
}
