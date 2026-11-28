package com.woodruff.watch

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** Woodruff Watch for Android tablets: the iPad's Watch page, playing here. */
class MainActivity : ComponentActivity() {
    private var signedIn by mutableStateOf(false)
    private var update by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        Library.load(this)
        signedIn = Google.signedIn(this)
        setContent {
            if (signedIn) WatchScreen(update) else SignIn { signedIn = true }
        }
        if (signedIn) refresh()
        checkForUpdate()
    }

    override fun onResume() {
        super.onResume()
        if (signedIn && !Library.state.value.busy && Library.state.value.movies.isEmpty()) refresh()
    }

    fun refresh() { lifecycleScope.launch { Library.refresh(this@MainActivity) } }

    /** A newer build on GitHub: the Update button installs it. */
    private fun checkForUpdate() {
        lifecycleScope.launch {
            val latest = withContext(Dispatchers.IO) {
                runCatching {
                    val conn = URL("https://api.github.com/repos/Blakew316/woodrufffamilyandroid/releases/latest").openConnection() as HttpURLConnection
                    conn.connectTimeout = 10_000; conn.readTimeout = 10_000
                    JSONObject(conn.inputStream.bufferedReader().readText()).optString("tag_name").removePrefix("build-").toIntOrNull()
                }.getOrNull()
            }
            if (latest != null && latest > BuildConfig.VERSION_CODE) {
                update = "https://github.com/Blakew316/woodrufffamilyandroid/releases/latest/download/WoodruffWatch.apk"
            }
        }
    }

    @androidx.compose.runtime.Composable
    private fun SignIn(done: () -> Unit) {
        val c = LocalContext.current
        var note by remember { mutableStateOf("") }
        var busy by remember { mutableStateOf(false) }
        Column(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Look.steel, Look.mid, Look.deep))),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Image(painterResource(R.drawable.emblem), null, Modifier.size(120.dp))
            Spacer(Modifier.height(18.dp))
            Text("Woodruff Watch", color = Color.White, fontSize = 40.sp, fontWeight = FontWeight.Black)
            Spacer(Modifier.height(36.dp))
            Pill(if (busy) "Signing in…" else "Sign in with Google", main = true) {
                if (busy) return@Pill
                busy = true
                note = "Sign in in the browser, then come back here."
                lifecycleScope.launch {
                    val problem = Google.signIn(c)
                    busy = false
                    if (problem == null) { done(); refresh() } else note = problem
                }
            }
            Spacer(Modifier.height(18.dp))
            Text(note, color = Look.ice, fontSize = 16.sp, textAlign = TextAlign.Center)
        }
    }
}
