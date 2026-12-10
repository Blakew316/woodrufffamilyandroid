package com.woodruff.watch

import android.os.Bundle
import android.util.Log
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

/**
 * A film or episode, the whole screen, from Google Drive (Media3, with FFmpeg's decoders for DTS and TrueHD sound).
 * Where it got to is kept every ten seconds and as it closes.
 *
 * Google is asked for the film in pieces that each name their end ([boundedDrive]), each with the sign-in of the
 * moment ([signedDrive]): never "from here to the end of the file", which uses up the family's daily allowance for
 * every device, and never with the sign-in the film opened with, which runs out within the hour. When Google says
 * that allowance is used up, the film says so and closes: asking again only uses more of it.
 */
@UnstableApi
class PlayerActivity : ComponentActivity() {
    private var player: ExoPlayer? = null
    private var ticker: Job? = null
    private var reopens = 0
    /** What this film has asked of Google, for the tablet's log as it closes. */
    private val asked = DriveTally()
    private lateinit var file: String
    private lateinit var label: String
    private lateinit var titleID: String

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        file = intent.getStringExtra("file") ?: return finish()
        label = intent.getStringExtra("label") ?: ""
        titleID = intent.getStringExtra("titleID") ?: ""
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        val view = PlayerView(this).apply {
            setShowNextButton(false); setShowPreviousButton(false)
            setFullscreenButtonClickListener { }
            keepScreenOn = true
        }
        setContentView(view)
        val start = (savedInstanceState?.getDouble("pos") ?: intent.getDoubleExtra("from", 0.0))
        open(view, start)
    }

    private fun open(view: PlayerView, at: Double) {
        lifecycleScope.launch {
            Google.token(this@PlayerActivity) ?: return@launch finish() // signed out: nothing to play with
            val http = DefaultHttpDataSource.Factory()
                .setConnectTimeoutMs(20_000).setReadTimeoutMs(30_000)
                .setAllowCrossProtocolRedirects(true)
            // Each piece is asked for on the player's own loading thread, never the main one: waiting there for a
            // renewed sign-in holds up nothing on screen.
            val app = applicationContext
            val drive = boundedDrive(signedDrive(http) { runBlocking { Google.token(app) } }, tally = asked)
            // FFmpeg's decoders first for the sound the tablet can't decode itself (DTS, TrueHD, AC-3 on some).
            val renderers = DefaultRenderersFactory(this@PlayerActivity)
                .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER)
                .setEnableDecoderFallback(true)
            player?.release()
            val p = ExoPlayer.Builder(this@PlayerActivity, renderers)
                .setMediaSourceFactory(DefaultMediaSourceFactory(drive)).build()
            player = p
            view.player = p
            p.setMediaItem(MediaItem.fromUri(Drive.mediaUrl(file)), (at * 1000).toLong())
            p.addListener(object : Player.Listener {
                override fun onPlaybackStateChanged(state: Int) {
                    if (state == Player.STATE_ENDED) { Progress.forget(this@PlayerActivity, file); finish() }
                    if (state == Player.STATE_READY) reopens = 0
                }
                override fun onPlayerError(error: PlaybackException) {
                    // Google's daily allowance is used up: said, and left alone (each new try asks for more of it).
                    val refusal = driveRefusal(error)
                    if (refusal != null && isDailyLimit(refusal.first, refusal.second)) {
                        Log.w("Drive", "$label: Google refused (${refusal.first} ${refusal.second}); it had ${asked.line()}")
                        Toast.makeText(this@PlayerActivity, DAILY_LIMIT, Toast.LENGTH_LONG).show()
                        keep()
                        return finish()
                    }
                    // Google turned the sign-in away, or the connection dropped: opened again where it was, a few times.
                    val here = p.currentPosition / 1000.0
                    if (reopens < 4) {
                        reopens++
                        Google.dropToken()
                        lifecycleScope.launch { delay(1500); open(view, here) }
                    } else finish()
                }
            })
            p.prepare()
            p.playWhenReady = true
            ticker?.cancel()
            ticker = lifecycleScope.launch { while (true) { delay(10_000); keep() } }
        }
    }

    private fun keep() {
        val p = player ?: return
        val dur = p.duration
        if (dur <= 0) return
        Progress.save(this, file, p.currentPosition / 1000.0, dur / 1000.0, titleID, label)
    }

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        player?.let { out.putDouble("pos", it.currentPosition / 1000.0) }
    }

    override fun onStop() {
        super.onStop()
        keep()
        player?.pause()
    }

    override fun onDestroy() {
        if (asked.requests > 0) Log.i("Drive", "$label: ${asked.line()}")
        ticker?.cancel()
        player?.release()
        player = null
        super.onDestroy()
    }
}
