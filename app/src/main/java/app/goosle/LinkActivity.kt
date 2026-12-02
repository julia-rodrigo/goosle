package app.goosle

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Receives YouTube links (tapped or shared) and asks where to watch:
 * ad-free in Goosle, or in the YouTube app. Remembers the choice if asked to.
 */
class LinkActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = Prefs(this)
        val link = findLink(intent)
        if (link == null) { finish(); return }

        when (prefs.youtubeOpen) {
            "goosle" -> { openInGoosle(link); return }
            "app" -> { openInYouTubeApp(link); return }
        }

        setContent {
            GoosleTheme {
                var remember by remember { mutableStateOf(false) }
                Box(
                    Modifier.fillMaxSize().background(Color.Black.copy(alpha = .55f)).clickable { finish() },
                    contentAlignment = Alignment.BottomCenter,
                ) {
                    Surface(
                        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
                        color = MaterialTheme.colorScheme.surface,
                        modifier = Modifier.fillMaxWidth().clickable(enabled = false) {},
                    ) {
                        Column(Modifier.navigationBarsPadding().padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text("Open in Goosle without ads?", fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                            Text("You opened a YouTube link.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Choice(primary = true, title = "Watch ad-free in Goosle", hint = "No ads, no Shorts, your filters") {
                                if (remember) prefs.youtubeOpen = "goosle"
                                openInGoosle(link)
                            }
                            Choice(primary = false, title = "Use the YouTube app", hint = "With ads") {
                                if (remember) prefs.youtubeOpen = "app"
                                openInYouTubeApp(link)
                            }
                            Row(Modifier.clickable { remember = !remember }, verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(checked = remember, onCheckedChange = { remember = it })
                                Text("Remember my choice")
                            }
                        }
                    }
                }
            }
        }
    }

    private fun openInGoosle(link: String) {
        YouTubeActivity.open(this, link)
        finish()
    }

    private fun openInYouTubeApp(link: String) {
        val i = Intent(Intent.ACTION_VIEW, Uri.parse(link)).setPackage(Apps.YOUTUBE.packages.first())
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        // Tell the watcher this visit to the YouTube app was chosen, so it doesn't ask again.
        GoosleService.allowYouTubeAppOnce = true
        if (runCatching { startActivity(i) }.isFailure) YouTubeActivity.open(this, link)
        finish()
    }

    companion object {
        private val LINK = Regex("""https?://(?:[\w-]+\.)?(?:youtube\.com|youtu\.be)/\S+""")

        fun findLink(intent: Intent?): String? {
            intent ?: return null
            intent.dataString?.let { if (YouTubeActivity.toMobileUrl(it) != null) return it }
            val text = intent.getStringExtra(Intent.EXTRA_TEXT) ?: return null
            return LINK.find(text)?.value
        }
    }
}

@Composable
private fun Choice(primary: Boolean, title: String, hint: String, onClick: () -> Unit) {
    val border = if (primary) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outline
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
            .border(if (primary) 2.dp else 1.dp, border, RoundedCornerShape(16.dp))
            .clickable(onClick = onClick).padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)).background(if (primary) Color(0xFF111111) else Color(0xFFE6E6E6))) {
            if (primary) Image(painterResource(R.drawable.goose), null, Modifier.fillMaxSize().scale(1.5f))
        }
        Spacer(Modifier.width(12.dp))
        Column {
            Text(title, fontWeight = FontWeight.SemiBold)
            Text(hint, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
