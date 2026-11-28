package com.woodruff.watch

import android.content.Context
import android.content.Intent
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.material3.Icon
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import kotlinx.coroutines.delay
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Woodruff's colours. */
object Look {
    val deep = Color(0xFF08111F)
    val mid = Color(0xFF1D3350)
    val steel = Color(0xFF38536F)
    val cyan = Color(0xFF3AADDF)
    val ice = Color(0xFFA8D4F5)
    val tile = Color(0xFF202124)
}

/** The page's sizes, as Woodruff's (WatchMetrics): the Apple TV's, as this screen's share of them. */
data class Metrics(val width: Float, val height: Float, val foot: Float = 0f) {
    private fun share(tv: Float, least: Float) = min(tv, max(least, (width * tv / 1920f).roundToInt().toFloat()))
    val poster get() = share(250f, 112f)
    val still get() = share(400f, 220f)
    val gap get() = share(40f, 10f)
    val side get() = share(100f, 20f)
    val heading get() = share(38f, 20f)
    val name get() = share(76f, 30f)
    val line get() = share(26f, 13f)
    val story get() = share(25f, 13f)
    val tile get() = share(25f, 13f)
    val tileLine get() = share(21f, 11f)
    val tileWords get() = (tile * 2.5f + tileLine * 1.3f + 2f)
    val headingGap get() = max(10f, gap / 2f)
    /** Where the first row starts: low, so the banner fills the screen with its words and Play near the bottom, and
     *  only the first row's heading and the top of its pictures show under them (a hint there's more below). */
    fun rowsTop(stills: Boolean): Float {
        val picture = if (stills) still * 9f / 16f else poster * 1.5f
        return max(height * 0.66f, height - foot - (heading * 1.25f + headingGap + picture * 0.2f))
    }
}

private val Float.d: Dp get() = this.dp
private val Float.s: TextUnit get() = this.sp

/** Watch: the banner, Continue Watching, then Recently Added, Top Rated and the genres, Movies or TV Shows. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun WatchScreen(update: String?) {
    val c = LocalContext.current
    val lib by Library.state.collectAsStateWithLifecycle()
    var section by remember { mutableStateOf(c.getSharedPreferences("ui", 0).getString("section", "movies") ?: "movies") }
    var opened by remember { mutableStateOf<Title?>(null) }
    var query by remember { mutableStateOf("") }
    BackHandler(enabled = query.isNotEmpty()) { query = "" }
    var progressTick by remember { mutableIntStateOf(0) }
    // Continue Watching follows the player: read again when the page comes back.
    LaunchedEffect(Unit) { while (true) { delay(4000); progressTick++ } }

    val titles = if (section == "movies") lib.movies else lib.shows
    val going = remember(progressTick, lib) {
        Progress.continueWatching(c).mapNotNull { (file, spot) ->
            val t = Library.title(spot.titleID) ?: return@mapNotNull null
            if (t.kind != (if (section == "movies") "movie" else "show")) null else Triple(t, file, spot)
        }
    }
    // The banner's titles, picked once and kept while the app's open (as the posters come in, the library is drawn
    // again and again: picking each time made the banner jump about). Picked again only while there aren't five with
    // a picture yet, or when one of them has gone.
    val kept = remember { mutableStateMapOf<String, List<String>>() }
    val featured = remember(titles, section) {
        val byId = titles.associateBy { it.id }
        val ids = kept[section]
        val still = ids?.mapNotNull { byId[it] }?.filter { it.backdrop != null }
        if (still != null && still.size == ids.size && still.size >= 5) still
        else Rows.featured(titles, section).also { kept[section] = it.map { t -> t.id } }
    }
    val rows = remember(titles, going) { Rows.rows(titles, going.map { it.first.id }.toSet()) }

    // Out of the search box: a touch anywhere else on the page, or the keyboard put away (back, or swiped down).
    val focus = LocalFocusManager.current
    val keyboardUp = WindowInsets.isImeVisible
    LaunchedEffect(keyboardUp) { if (!keyboardUp) focus.clearFocus() }
    BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black).pointerInput(Unit) {
        awaitEachGesture {
            awaitFirstDown(pass = PointerEventPass.Initial)
            focus.clearFocus()
        }
    }) {
        val foot = with(LocalDensity.current) { WindowInsets.navigationBars.getBottom(this).toDp().value }
        val m = Metrics(maxWidth.value, maxHeight.value, foot)
        if (query.isNotBlank()) {
            SearchResults(query, lib, m) { opened = it }
        } else if (titles.isEmpty()) {
            Empty(lib)
        } else {
            LazyColumn(Modifier.fillMaxSize()) {
                item(key = "banner") {
                    val rowsTop = m.rowsTop(stills = going.isNotEmpty())
                    Box(Modifier.fillMaxWidth().height(max(m.height, rowsTop + m.heading * 1.25f + m.headingGap + m.still * 0.6f + m.tileWords + 8f).d)) {
                        Billboard(featured, m, rowsTop, onOpen = { opened = it }, onPlay = { if (it.file != null) play(c, it) else opened = it })
                        Column(Modifier.padding(top = rowsTop.d)) {
                            if (going.isNotEmpty()) ContinueRow(going, m) { t, file, spot -> playFile(c, t, file, spot.label, null) }
                            else rows.firstOrNull()?.let { PosterRow(it.first, it.second, m) { t -> opened = t } }
                        }
                    }
                }
                val rest = if (going.isNotEmpty()) rows else rows.drop(1)
                items(rest, key = { it.first }) { (name, list) ->
                    Box(Modifier.padding(top = (m.gap * 0.8f).d)) { PosterRow(name, list, m) { opened = it } }
                }
                item { Spacer(Modifier.height(48.dp)) }
            }
        }
        // Movies | TV Shows, floating over the banner; Update beside it when there's a newer build.
        Row(Modifier.align(Alignment.TopCenter).padding(top = 18.dp), verticalAlignment = Alignment.CenterVertically) {
            Switcher(section) {
                section = it
                c.getSharedPreferences("ui", 0).edit().putString("section", it).apply()
            }
        }
        // Top right: Update (when there's a newer build), and the search.
        Row(Modifier.align(Alignment.TopEnd).padding(top = 18.dp, end = (m.side * 0.6f).d),
            horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            if (update != null) {
                Text("Update", color = Color.Black, fontWeight = FontWeight.Bold, fontSize = 15.sp,
                    modifier = Modifier.clip(CircleShape).background(Color.White)
                        .clickable { c.startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(update))) }
                        .padding(horizontal = 18.dp, vertical = 11.dp))
            }
            SearchField(query) { query = it }
        }
    }
    opened?.let { t -> TitleSheet(t, onClose = { opened = null }) }
}

/** The search box, in a pill like the switch: a magnifier, the words, a clear button. */
@Composable
private fun SearchField(query: String, change: (String) -> Unit) {
    val focus = LocalFocusManager.current
    Row(Modifier.width(300.dp).height(48.dp).clip(CircleShape).background(Color(0x99151A22))
        .border(1.dp, Color.White.copy(alpha = 0.14f), CircleShape).padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Filled.Search, null, tint = Color.White.copy(alpha = 0.7f), modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(8.dp))
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (query.isEmpty()) Text("Search movies and shows", color = Color.White.copy(alpha = 0.5f), fontSize = 16.sp)
            BasicTextField(query, change, singleLine = true, cursorBrush = SolidColor(Look.ice),
                textStyle = TextStyle(color = Color.White, fontSize = 16.sp),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
                modifier = Modifier.fillMaxWidth())
        }
        if (query.isNotEmpty()) {
            Icon(Icons.Filled.Close, "Clear", tint = Color.White.copy(alpha = 0.7f),
                modifier = Modifier.size(22.dp).clip(CircleShape).clickable { change(""); focus.clearFocus() })
        }
    }
}

/** What the search found: movies and shows whose name has the words typed, A–Z. */
@Composable
private fun SearchResults(query: String, lib: LibraryState, m: Metrics, open: (Title) -> Unit) {
    val words = query.trim().split(Regex("\\s+"))
    val found = remember(query, lib) {
        (lib.movies + lib.shows).filter { t -> words.all { t.title.contains(it, ignoreCase = true) } }
            .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.title })
    }
    if (found.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("Nothing called “$query”", color = Color.White.copy(alpha = 0.6f), fontSize = 20.sp)
        }
        return
    }
    LazyVerticalGrid(GridCells.Adaptive(m.poster.d), Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = m.side.d, end = m.side.d, top = 96.dp, bottom = 40.dp),
        horizontalArrangement = Arrangement.spacedBy(m.gap.d), verticalArrangement = Arrangement.spacedBy(m.gap.d)) {
        gridItems(found, key = { it.id }) { t -> Poster(t, m) { open(t) } }
    }
}

@Composable
private fun Empty(lib: LibraryState) {
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        if (lib.problem != null) {
            Text(lib.problem, color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
        } else {
            CircularProgressIndicator(color = Look.ice)
            Spacer(Modifier.height(16.dp))
            Text("Reading the library from Google Drive", color = Color.White.copy(alpha = 0.7f), fontSize = 17.sp)
        }
    }
}

@Composable
private fun Switcher(section: String, pick: (String) -> Unit) {
    Row(Modifier.clip(CircleShape).background(Color(0x99151A22)).border(1.dp, Color.White.copy(alpha = 0.14f), CircleShape).padding(4.dp)) {
        listOf("movies" to "Movies", "shows" to "TV Shows").forEach { (k, name) ->
            val on = k == section
            Text(name, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.clip(CircleShape).background(if (on) Color.White.copy(alpha = 0.28f) else Color.Transparent)
                    .clickable { pick(k) }.padding(horizontal = 30.dp, vertical = 10.dp))
        }
    }
}

/** The whole-screen banner: one title at a time, every twelve seconds, a swipe turns it. */
@Composable
private fun Billboard(titles: List<Title>, m: Metrics, rowsTop: Float, onOpen: (Title) -> Unit, onPlay: (Title) -> Unit) {
    if (titles.isEmpty()) return
    val ids = titles.map { it.id }
    var page by remember(ids) { mutableIntStateOf(0) }
    LaunchedEffect(page, ids) {
        delay(12_000)
        if (titles.size > 1) page = (page + 1) % titles.size
    }
    val t = titles[page.coerceIn(0, titles.size - 1)]
    Box(Modifier.fillMaxWidth().height(m.height.d)
        .pointerInput(ids) {
            var dx = 0f
            detectHorizontalDragGestures(onDragStart = { dx = 0f }, onDragEnd = {
                if (titles.size > 1 && kotlin.math.abs(dx) > 60) page = (page + (if (dx < 0) 1 else titles.size - 1)) % titles.size
            }) { _, d -> dx += d }
        }) {
        AnimatedContent(t, transitionSpec = { fadeIn(tween(900)) togetherWith fadeOut(tween(900)) }, label = "banner") { shown ->
            AsyncImage(shown.backdrop ?: shown.poster, null, contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize().clickable { onOpen(shown) })
        }
        // The shades: from the left behind the words, and down into the page under the banner.
        Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(0f to Color.Black.copy(alpha = 0.75f), 0.55f to Color.Transparent)))
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to Color.Black.copy(alpha = 0.35f), 0.2f to Color.Transparent,
            0.5f to Color.Transparent, 0.85f to Color.Black.copy(alpha = 0.8f), 1f to Color.Black)))
        // The words and the buttons in one stack, held by its foot just above the first row: a name on two lines
        // pushes the words up, never down over Play and Details.
        val foot = (m.height - rowsTop + m.heading * 0.35f + 10f).d
        Column(Modifier.align(Alignment.BottomStart).padding(start = m.side.d, end = m.side.d, bottom = foot)
            .widthIn(max = (m.width * 0.52f).d)) {
            AnimatedContent(t, transitionSpec = { fadeIn(tween(700)) togetherWith fadeOut(tween(500)) }, label = "words") { shown ->
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(shown.title, color = Color.White, fontSize = m.name.s, fontWeight = FontWeight.Black, maxLines = 2,
                        lineHeight = (m.name * 1.05f).s, overflow = TextOverflow.Ellipsis)
                    Text(about(shown), color = Color.White.copy(alpha = 0.85f), fontSize = m.line.s, fontWeight = FontWeight.SemiBold)
                    shown.overview?.let { Text(it, color = Color.White.copy(alpha = 0.85f), fontSize = m.story.s, maxLines = 3, overflow = TextOverflow.Ellipsis) }
                }
            }
            Spacer(Modifier.height(22.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                Pill("Play", main = true, icon = true) { onPlay(t) }
                Pill("Details", main = false) { onOpen(t) }
            }
        }
        Row(Modifier.align(Alignment.BottomEnd).padding(end = m.side.d, bottom = foot + 22.dp),
            horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            titles.indices.forEach { i ->
                Box(Modifier.size(8.dp).clip(CircleShape).background(Color.White.copy(alpha = if (i == page) 1f else 0.4f)))
            }
        }
    }
}

fun about(t: Title): String = listOfNotNull(
    t.year?.toString(),
    t.genres.take(2).joinToString(", ").ifEmpty { null },
    t.rating?.let { "★ " + String.format("%.1f", it) },
).joinToString(" · ").ifEmpty { if (t.kind == "movie") "Movie" else "TV Show" }

@Composable
fun Pill(text: String, main: Boolean, icon: Boolean = false, onClick: () -> Unit) {
    Row(Modifier.height(52.dp).clip(CircleShape)
        .background(if (main) Color.White else Color(0xCC2A2D33))
        .border(1.dp, if (main) Color.Transparent else Color.White.copy(alpha = 0.18f), CircleShape)
        .clickable(onClick = onClick).padding(horizontal = 26.dp), verticalAlignment = Alignment.CenterVertically) {
        if (icon) { Icon(Icons.Filled.PlayArrow, null, tint = Color.Black, modifier = Modifier.size(26.dp)); Spacer(Modifier.width(6.dp)) }
        Text(text, color = if (main) Color.Black else Color.White, fontSize = 19.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun Heading(text: String, m: Metrics) {
    Text(text, color = Color.White, fontSize = m.heading.s, fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(start = m.side.d, bottom = m.headingGap.d))
}

@Composable
private fun ContinueRow(going: List<Triple<Title, String, Progress.Spot>>, m: Metrics, play: (Title, String, Progress.Spot) -> Unit) {
    Column {
        Heading("Continue Watching", m)
        LazyRow(contentPadding = PaddingValues(horizontal = m.side.d), horizontalArrangement = Arrangement.spacedBy(m.gap.d)) {
            items(going, key = { it.second }) { (t, file, spot) ->
                Column(Modifier.width(m.still.d).clickable { play(t, file, spot) }) {
                    Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(14.dp)).background(Look.tile)) {
                        AsyncImage(t.backdrop ?: t.poster, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.5f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.55f))))
                        Bar(spot.pos / spot.dur, Modifier.align(Alignment.BottomCenter).padding(horizontal = 14.dp, vertical = 12.dp))
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(spot.label, color = Color.White, fontSize = m.tile.s, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(left(spot.pos, spot.dur), color = Color.White.copy(alpha = 0.6f), fontSize = m.tileLine.s)
                }
            }
        }
    }
}

@Composable
private fun PosterRow(name: String, titles: List<Title>, m: Metrics, open: (Title) -> Unit) {
    val c = LocalContext.current
    Column {
        Heading(name, m)
        LazyRow(contentPadding = PaddingValues(horizontal = m.side.d), horizontalArrangement = Arrangement.spacedBy(m.gap.d)) {
            items(titles, key = { it.id }) { t -> Poster(t, m, Modifier.width(m.poster.d)) { open(t) } }
        }
    }
}

@Composable
private fun Poster(t: Title, m: Metrics, modifier: Modifier = Modifier, open: () -> Unit) {
    val c = LocalContext.current
                Column(modifier.clickable { open() }) {
                    Box(Modifier.fillMaxWidth().aspectRatio(2f / 3f).clip(RoundedCornerShape(12.dp)).background(Look.tile)) {
                        if (t.poster == null) {
                            Text(t.title, color = Color.White.copy(alpha = 0.6f), fontSize = m.tileLine.s, fontWeight = FontWeight.Bold,
                                modifier = Modifier.align(Alignment.Center).padding(8.dp))
                        }
                        AsyncImage(t.poster, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                        t.file?.let { f -> Progress.spot(c, f) }?.let { s -> Bar(s.pos / s.dur, Modifier.align(Alignment.BottomCenter).padding(8.dp)) }
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(t.title, color = Color.White, fontSize = m.tile.s, fontWeight = FontWeight.SemiBold, maxLines = 2,
                        lineHeight = (m.tile * 1.2f).s, overflow = TextOverflow.Ellipsis)
                    t.year?.let { Text(it.toString(), color = Color.White.copy(alpha = 0.6f), fontSize = m.tileLine.s) }
                }
}

@Composable
fun Bar(value: Double, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().height(5.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.3f))) {
        Box(Modifier.fillMaxWidth(value.coerceIn(0.02, 1.0).toFloat()).fillMaxHeight().clip(CircleShape).background(Color.White))
    }
}

fun left(pos: Double, dur: Double): String {
    val m = ((dur - pos) / 60).toInt().coerceAtLeast(1)
    return if (m >= 60) "${m / 60}h ${m % 60}m left" else "${m}m left"
}

/** A film from the banner plays straight away; a show opens its page (to pick the episode). */
fun play(c: Context, t: Title) {
    val f = t.file ?: return
    playFile(c, t, f, t.title, null)
}

fun playFile(c: Context, t: Title, file: String, label: String, from: Double?) {
    c.startActivity(Intent(c, PlayerActivity::class.java)
        .putExtra("file", file).putExtra("label", label).putExtra("titleID", t.id)
        .putExtra("from", from ?: Progress.spot(c, file)?.pos ?: 0.0))
}
