package com.woodruff.watch

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage

/** A title's page, in a card over the Watch page: its picture, story, Play; a show's seasons and episodes. */
@Composable
fun TitleSheet(t: Title, onClose: () -> Unit) {
    val c = LocalContext.current
    var episodes by remember(t.id) { mutableStateOf<List<Episode>?>(null) }
    var failed by remember(t.id) { mutableStateOf(false) }
    var season by remember(t.id) { mutableIntStateOf(1) }
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(t.id, tick) {
        if (t.kind != "show") return@LaunchedEffect
        val list = Library.episodes(c, t)
        if (list == null) { failed = true; return@LaunchedEffect }
        episodes = list
        // The season of the episode last watched, else the first.
        val last = Progress.continueWatching(c).firstOrNull { it.second.titleID == t.id }
        season = last?.let { l -> list.firstOrNull { it.file == l.first }?.season } ?: list.firstOrNull()?.season ?: 1
    }

    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        BoxWithConstraints(Modifier.fillMaxSize().clickable(onClick = onClose), contentAlignment = Alignment.Center) {
            val w = minOf(maxWidth * 0.86f, 980.dp)
            Box(Modifier.width(w).fillMaxHeight(0.9f).clip(RoundedCornerShape(28.dp)).background(Color(0xFF111316))
                .border(1.dp, Color.White.copy(alpha = 0.1f), RoundedCornerShape(28.dp)).clickable(enabled = false) {}) {
                LazyColumn(Modifier.fillMaxSize()) {
                    item {
                        Box(Modifier.fillMaxWidth().aspectRatio(16f / 7.5f)) {
                            AsyncImage(t.backdrop ?: t.poster, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.45f to Color.Transparent, 1f to Color(0xFF111316))))
                        }
                    }
                    item {
                        Column(Modifier.padding(horizontal = 36.dp).offset(y = (-36).dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                            Text(t.title, color = Color.White, fontSize = 40.sp, fontWeight = FontWeight.Black, lineHeight = 44.sp)
                            Text(about(t) + (if (t.kind == "movie") "" else " · TV Show"), color = Color.White.copy(alpha = 0.7f),
                                fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                            if (t.kind == "movie") MovieButtons(t, onClose) else ShowButton(t, episodes, onClose)
                            t.overview?.let { Text(it, color = Color.White.copy(alpha = 0.85f), fontSize = 17.sp, lineHeight = 25.sp) }
                        }
                    }
                    if (t.kind == "show") {
                        val eps = episodes
                        when {
                            eps != null -> {
                                val seasons = eps.map { it.season }.distinct().sorted()
                                if (seasons.size > 1) item {
                                    LazyRow(contentPadding = PaddingValues(horizontal = 36.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                        items(seasons) { s ->
                                            val on = s == season
                                            Text(if (s == 0) "Specials" else "Season $s", color = if (on) Color.Black else Color.White,
                                                fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
                                                modifier = Modifier.clip(CircleShape).background(if (on) Color.White else Color.White.copy(alpha = 0.1f))
                                                    .clickable { season = s }.padding(horizontal = 20.dp, vertical = 10.dp))
                                        }
                                    }
                                }
                                items(eps.filter { it.season == season }, key = { it.file }) { e -> EpisodeRow(t, e, onClose) }
                            }
                            failed -> item {
                                Text("Couldn't read the episodes. Tap to try again.", color = Color.White.copy(alpha = 0.7f), fontSize = 16.sp,
                                    modifier = Modifier.padding(36.dp).clickable { failed = false; tick++ })
                            }
                            else -> item {
                                Row(Modifier.padding(36.dp), verticalAlignment = Alignment.CenterVertically) {
                                    CircularProgressIndicator(color = Look.ice, modifier = Modifier.size(22.dp), strokeWidth = 2.dp)
                                    Spacer(Modifier.width(12.dp))
                                    Text("Getting the episodes", color = Color.White.copy(alpha = 0.7f), fontSize = 16.sp)
                                }
                            }
                        }
                    }
                    item { Spacer(Modifier.height(36.dp)) }
                }
                Box(Modifier.align(Alignment.TopEnd).padding(18.dp).size(44.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.55f))
                    .clickable(onClick = onClose), contentAlignment = Alignment.Center) {
                    Icon(Icons.Filled.Close, "Close", tint = Color.White)
                }
            }
        }
    }
}

@Composable
private fun MovieButtons(t: Title, close: () -> Unit) {
    val c = LocalContext.current
    val f = t.file ?: return
    val spot = remember(f) { Progress.spot(c, f) }
    Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Pill(if (spot != null) "Resume · ${left(spot.pos, spot.dur)}" else "Play", main = true, icon = true) {
            close(); playFile(c, t, f, t.title, null)
        }
        if (spot != null) Pill("Start Over", main = false) { close(); playFile(c, t, f, t.title, 0.0) }
    }
}

@Composable
private fun ShowButton(t: Title, eps: List<Episode>?, close: () -> Unit) {
    val c = LocalContext.current
    val list = eps ?: return
    val last = remember(list) { Progress.continueWatching(c).firstOrNull { it.second.titleID == t.id } }
    val next = last?.let { l -> list.firstOrNull { it.file == l.first } } ?: list.firstOrNull() ?: return
    val code = "S${next.season} E${next.number ?: 1}"
    Pill(if (last != null) "Resume $code" else "Play $code", main = true, icon = true) {
        close(); playFile(c, t, next.file, "${t.title} · $code", null)
    }
}

@Composable
private fun EpisodeRow(t: Title, e: Episode, close: () -> Unit) {
    val c = LocalContext.current
    val spot = remember(e.file) { Progress.spot(c, e.file) }
    Row(Modifier.padding(horizontal = 36.dp, vertical = 5.dp).fillMaxWidth().clip(RoundedCornerShape(16.dp))
        .background(Color.White.copy(alpha = 0.06f))
        .clickable { close(); playFile(c, t, e.file, "${t.title} · S${e.season} E${e.number ?: 1}", null) }
        .padding(18.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(e.number?.toString() ?: "·", color = Color.White.copy(alpha = 0.5f), fontSize = 22.sp, fontWeight = FontWeight.Bold,
            modifier = Modifier.width(44.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(e.label, color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (spot != null) Bar(spot.pos / spot.dur, Modifier.widthIn(max = 320.dp))
            else e.durationMs?.let { Text("${(it / 60000).toInt()} min", color = Color.White.copy(alpha = 0.55f), fontSize = 14.sp) }
        }
        Icon(Icons.Filled.PlayArrow, null, tint = Color.White.copy(alpha = 0.6f))
    }
}
