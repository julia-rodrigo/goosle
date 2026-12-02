package app.goosle

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

/**
 * Anime screen: search any show or episode (info from AniList's free API) and see where to
 * watch it legally. Free official episodes on YouTube play ad-free in Goosle.
 */
class AnimeActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { GoosleTheme { AnimeScreen(this) } }
    }
}

/* -------------------------------------------------------------------- */
/* AniList                                                               */
/* -------------------------------------------------------------------- */

private class Show(
    val title: String,
    val altTitle: String?,
    val episodes: Int?,
    val year: Int?,
    val format: String?,
    val cover: String?,
    val siteUrl: String,
    val watchLinks: List<Pair<String, String>>, // site to url
    val episodeList: List<Episode>,
)

private class Episode(val title: String, val url: String, val site: String, val thumb: String?, val number: Int?)

private object AniList {
    private const val ENDPOINT = "https://graphql.anilist.co"
    private const val QUERY = """
        query (${'$'}search: String) {
          Page(perPage: 8) {
            media(search: ${'$'}search, type: ANIME, sort: SEARCH_MATCH, isAdult: false) {
              title { romaji english }
              episodes seasonYear format siteUrl
              coverImage { medium }
              externalLinks { site url type }
              streamingEpisodes { title thumbnail url site }
            }
          }
        }"""

    fun search(text: String): List<Show> {
        val conn = URL(ENDPOINT).openConnection() as HttpURLConnection
        conn.requestMethod = "POST"
        conn.connectTimeout = 15000
        conn.readTimeout = 20000
        conn.doOutput = true
        conn.setRequestProperty("Content-Type", "application/json")
        conn.setRequestProperty("Accept", "application/json")
        val body = JSONObject().put("query", QUERY).put("variables", JSONObject().put("search", text))
        conn.outputStream.use { it.write(body.toString().toByteArray()) }
        val json = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
        val media = json.getJSONObject("data").getJSONObject("Page").getJSONArray("media")
        return (0 until media.length()).map { i ->
            val m = media.getJSONObject(i)
            val t = m.getJSONObject("title")
            val english = t.optString("english").takeIf { it.isNotBlank() && it != "null" }
            val romaji = t.optString("romaji")
            val links = m.optJSONArray("externalLinks")
            val eps = m.optJSONArray("streamingEpisodes")
            Show(
                title = english ?: romaji,
                altTitle = romaji.takeIf { english != null && it != english },
                episodes = m.optInt("episodes").takeIf { it > 0 },
                year = m.optInt("seasonYear").takeIf { it > 0 },
                format = m.optString("format").takeIf { it.isNotBlank() && it != "null" }?.replace('_', ' '),
                cover = m.optJSONObject("coverImage")?.optString("medium"),
                siteUrl = m.optString("siteUrl"),
                watchLinks = (0 until (links?.length() ?: 0)).mapNotNull { j ->
                    val l = links!!.getJSONObject(j)
                    if (l.optString("type") == "STREAMING") l.optString("site") to l.optString("url") else null
                }.distinctBy { it.first },
                episodeList = (0 until (eps?.length() ?: 0)).map { j ->
                    val e = eps!!.getJSONObject(j)
                    val title = e.optString("title")
                    Episode(
                        title = title,
                        url = e.optString("url"),
                        site = e.optString("site"),
                        thumb = e.optString("thumbnail").takeIf { it.startsWith("http") },
                        number = Regex("""(?i)episode\s*(\d+)""").find(title)?.groupValues?.get(1)?.toIntOrNull(),
                    )
                }.sortedBy { it.number ?: Int.MAX_VALUE },
            )
        }
    }
}

/** "frieren episode 5" → ("frieren", 5). */
internal fun splitEpisode(q: String): Pair<String, Int?> {
    val m = Regex("""^(.*?)\s*(?:episode|ep\.?|e)\s*(\d{1,4})\s*$""", RegexOption.IGNORE_CASE).find(q.trim())
    return if (m != null && m.groupValues[1].isNotBlank()) m.groupValues[1].trim() to m.groupValues[2].toInt() else q.trim() to null
}

/* -------------------------------------------------------------------- */
/* Images                                                                */
/* -------------------------------------------------------------------- */

private val imageCache = ConcurrentHashMap<String, Bitmap>()

@Composable
private fun NetImage(url: String?, modifier: Modifier) {
    var bmp by remember(url) { mutableStateOf(url?.let { imageCache[it] }) }
    LaunchedEffect(url) {
        if (url == null || bmp != null) return@LaunchedEffect
        bmp = withContext(Dispatchers.IO) {
            runCatching { URL(url).openStream().use { BitmapFactory.decodeStream(it) } }.getOrNull()?.also { imageCache[url] = it }
        }
    }
    Box(modifier.background(MaterialTheme.colorScheme.surfaceVariant)) {
        bmp?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
    }
}

/* -------------------------------------------------------------------- */
/* Screen                                                                */
/* -------------------------------------------------------------------- */

@Composable
private fun AnimeScreen(activity: ComponentActivity) {
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf("") }
    var results by remember { mutableStateOf<List<Show>?>(null) }
    var episodeWanted by remember { mutableStateOf<Int?>(null) }
    var open by remember { mutableStateOf<Show?>(null) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    fun search() {
        val (title, ep) = splitEpisode(query)
        if (title.isBlank()) return
        loading = true; error = null; open = null; episodeWanted = ep
        scope.launch {
            val r = withContext(Dispatchers.IO) { runCatching { AniList.search(title) } }
            loading = false
            r.onSuccess { list ->
                results = list
                // Searching for a specific episode jumps straight into the best match.
                if (ep != null && list.isNotEmpty()) open = list.first()
            }.onFailure { error = "Couldn't search right now. Check your connection and try again." }
        }
    }

    fun openUrl(url: String) {
        val u = Uri.parse(url)
        if (YouTubeActivity.isYouTube(u.host)) YouTubeActivity.open(activity, url)
        else runCatching { activity.startActivity(Intent(Intent.ACTION_VIEW, u)) }
    }

    Scaffold(containerColor = MaterialTheme.colorScheme.background) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                GooseMark(36)
                Spacer(Modifier.width(10.dp))
                OutlinedTextField(
                    query, { query = it },
                    placeholder = { Text("Anime or episode, e.g. frieren episode 5") },
                    singleLine = true, shape = RoundedCornerShape(99.dp), modifier = Modifier.weight(1f),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { search() }),
                )
            }
            when {
                loading -> Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                error != null -> Note(error!!, Modifier.padding(16.dp))
                open != null -> {
                    BackHandler { open = null }
                    ShowDetail(open!!, episodeWanted, ::openUrl)
                }
                results == null -> Note(
                    "Search any anime, or an episode like “one piece episode 1000”. Free official episodes play ad-free in Goosle; " +
                        "for everything else Goosle shows where it's legally streamed.",
                    Modifier.padding(16.dp),
                )
                results!!.isEmpty() -> Note("No anime found. Try the Japanese or English title.", Modifier.padding(16.dp))
                else -> LazyColumn(Modifier.fillMaxSize()) {
                    items(results!!) { show ->
                        Row(Modifier.fillMaxWidth().clickable { open = show }.padding(horizontal = 16.dp, vertical = 8.dp)) {
                            NetImage(show.cover, Modifier.size(56.dp, 80.dp).clip(RoundedCornerShape(8.dp)))
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(show.title, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Text(meta(show), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun meta(s: Show) = listOfNotNull(s.format, s.episodes?.let { "$it episodes" }, s.year?.toString()).joinToString(" · ")

@Composable
private fun ShowDetail(show: Show, wanted: Int?, openUrl: (String) -> Unit) {
    val free = show.watchLinks.filter { it.first.equals("YouTube", true) }
    val paid = show.watchLinks.filterNot { it.first.equals("YouTube", true) }
    val target = wanted?.let { n -> show.episodeList.firstOrNull { it.number == n } }

    LazyColumn(Modifier.fillMaxSize()) {
        item {
            Row(Modifier.fillMaxWidth().padding(16.dp)) {
                NetImage(show.cover, Modifier.size(64.dp, 92.dp).clip(RoundedCornerShape(8.dp)))
                Spacer(Modifier.width(12.dp))
                Column {
                    Text(show.title, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                    show.altTitle?.let { Text(it, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    Text(meta(show), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text("Info from AniList", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        if (wanted != null) item {
            if (target != null) EpisodeRow(target, highlight = true, openUrl)
            else Note("Episode $wanted isn't listed for this show. Try the places to watch below.", Modifier.padding(horizontal = 16.dp))
        }
        if (free.isNotEmpty()) {
            item { SectionTitle("Free and official · plays ad-free in Goosle") }
            items(free) { (site, url) -> LinkRow("Official $site channel", url, openUrl) }
        }
        if (paid.isNotEmpty()) {
            item { SectionTitle("Where to watch") }
            items(paid) { (site, url) -> LinkRow("Watch on $site ↗", url, openUrl) }
        }
        val rest = show.episodeList.filter { it !== target }
        if (rest.isNotEmpty()) {
            item { SectionTitle("Episodes") }
            items(rest) { EpisodeRow(it, highlight = false, openUrl) }
        }
        if (free.isEmpty() && paid.isEmpty() && show.episodeList.isEmpty()) item {
            Note("No legal streaming links are listed for this show yet.", Modifier.padding(16.dp))
        }
        item {
            OutlinedButton(
                onClick = { openUrl(YouTubeActivity.searchUrl(show.title + (wanted?.let { " episode $it" } ?: "") + " official")) },
                modifier = Modifier.padding(16.dp),
            ) { Text("Search YouTube in Goosle") }
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(text, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 16.dp, top = 16.dp, bottom = 6.dp))
}

@Composable
private fun LinkRow(label: String, url: String, openUrl: (String) -> Unit) {
    Text(
        label, fontWeight = FontWeight.Medium,
        modifier = Modifier.fillMaxWidth().clickable { openUrl(url) }.padding(horizontal = 16.dp, vertical = 10.dp),
    )
}

@Composable
private fun EpisodeRow(e: Episode, highlight: Boolean, openUrl: (String) -> Unit) {
    val shape = RoundedCornerShape(12.dp)
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp).clip(shape)
            .then(if (highlight) Modifier.border(2.dp, MaterialTheme.colorScheme.onSurface, shape) else Modifier)
            .clickable { openUrl(e.url) }.padding(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        NetImage(e.thumb, Modifier.size(112.dp, 63.dp).clip(RoundedCornerShape(8.dp)))
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(e.title, fontWeight = FontWeight.SemiBold, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text("Watch on ${e.site} ↗", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
