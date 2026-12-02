package app.goosle

import android.content.Intent
import android.graphics.Bitmap
import android.net.VpnService
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** App ad check: pick an app, use it for a while, see and block the ad servers it used. */
class AdCheckActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Thread { Blocklist.load(this) }.start()
        setContent { GoosleTheme { AdCheckScreen(this, Prefs(this)) } }
    }
}

private class InstalledApp(val pkg: String, val label: String, val icon: Bitmap?)

@Composable
private fun AdCheckScreen(activity: ComponentActivity, prefs: Prefs) {
    var apps by remember { mutableStateOf<List<InstalledApp>?>(null) }
    var checking by remember { mutableStateOf(AdCheck.checkingPackage) }
    var showing by remember { mutableStateOf<String?>(null) }
    var pendingPkg by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        apps = withContext(Dispatchers.IO) {
            val pm = activity.packageManager
            pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
                .map { it.activityInfo.packageName }.distinct().filter { it != activity.packageName }
                .mapNotNull { pkg ->
                    runCatching {
                        val info = pm.getApplicationInfo(pkg, 0)
                        InstalledApp(pkg, pm.getApplicationLabel(info).toString(), runCatching { pm.getApplicationIcon(pkg).toBitmap(96, 96) }.getOrNull())
                    }.getOrNull()
                }.sortedBy { it.label.lowercase() }
        }
    }

    fun begin(pkg: String) {
        AdCheck.start(activity, pkg)
        checking = pkg
    }

    val vpnConsent = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        val pkg = pendingPkg
        if (pkg != null && VpnService.prepare(activity) == null) begin(pkg)
        else Toast.makeText(activity, "Goosle needs the VPN permission to check apps", Toast.LENGTH_LONG).show()
    }

    fun requestCheck(pkg: String) {
        pendingPkg = pkg
        val ask = VpnService.prepare(activity)
        if (ask != null) vpnConsent.launch(ask) else begin(pkg)
    }

    val label = { pkg: String -> apps?.firstOrNull { it.pkg == pkg }?.label ?: pkg }

    Scaffold(containerColor = MaterialTheme.colorScheme.background) { pad ->
        Box(Modifier.padding(pad).fillMaxSize()) {
            val c = checking
            val s = showing
            when {
                c != null -> CheckingView(label(c), onOpen = {
                    activity.packageManager.getLaunchIntentForPackage(c)?.let { activity.startActivity(it) }
                }, onStop = {
                    AdCheck.stop(activity)
                    checking = null
                    showing = c
                })
                s != null -> {
                    BackHandler { showing = null }
                    ResultsView(prefs, s, label(s), onBack = { showing = null }, onRecheck = { requestCheck(s) }, activity = activity)
                }
                else -> AppList(apps, activity, onCheck = ::requestCheck, onOpen = { showing = it })
            }
        }
    }
}

@Composable
private fun Header(title: String) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        GooseMark(36)
        Spacer(Modifier.width(10.dp))
        Text(title, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun AppList(apps: List<InstalledApp>?, activity: ComponentActivity, onCheck: (String) -> Unit, onOpen: (String) -> Unit) {
    var query by remember { mutableStateOf("") }
    Column(Modifier.fillMaxSize()) {
        Header("App ad check")
        Text(
            "Pick an app. Goosle watches which servers it uses while you use it, and finds its ad servers.",
            Modifier.padding(horizontal = 16.dp).clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceVariant).padding(12.dp),
            fontSize = 14.sp,
        )
        OutlinedTextField(
            query, { query = it }, placeholder = { Text("Search your apps") }, singleLine = true,
            shape = RoundedCornerShape(99.dp), modifier = Modifier.fillMaxWidth().padding(16.dp),
        )
        if (apps == null) {
            Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            return@Column
        }
        val shown = apps.filter { query.isBlank() || it.label.contains(query, true) }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp)) {
            items(shown, key = { it.pkg }) { app ->
                val result = remember(app.pkg) { AdCheck.results(activity, app.pkg) }
                Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (app.icon != null) Image(app.icon.asImageBitmap(), null, Modifier.size(40.dp).clip(RoundedCornerShape(10.dp)))
                    else Box(Modifier.size(40.dp).clip(RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.surfaceVariant))
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(app.label, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            if (result == null) "Not checked yet" else "Checked · ${result.size} servers",
                            fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (result == null) Button(onClick = { onCheck(app.pkg) }) { Text("Check") }
                    else OutlinedButton(onClick = { onOpen(app.pkg) }) { Text("Open") }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outline)
            }
        }
    }
}

@Composable
private fun CheckingView(appName: String, onOpen: () -> Unit, onStop: () -> Unit) {
    var count by remember { mutableIntStateOf(AdCheck.liveCount) }
    var blocked by remember { mutableIntStateOf(AdCheck.liveBlocked) }
    LaunchedEffect(Unit) { while (true) { count = AdCheck.liveCount; blocked = AdCheck.liveBlocked; delay(1000) } }
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        Header("Checking $appName")
        Spacer(Modifier.height(24.dp))
        Box(
            Modifier.size(110.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center,
        ) {
            Box(Modifier.size(80.dp).clip(CircleShape).background(Color(0xFF111111)), contentAlignment = Alignment.Center) {
                Text("REC", color = Color.White, fontWeight = FontWeight.Bold)
            }
        }
        Text("$count", fontSize = 34.sp, fontWeight = FontWeight.ExtraBold, modifier = Modifier.padding(top = 10.dp))
        Text("servers seen so far · $blocked ad servers blocked", color = MaterialTheme.colorScheme.onSurfaceVariant)
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Note("1. Open $appName.\n2. Use it until an ad would normally play.\n3. Come back here and tap Stop.")
            Note("While checking, only $appName goes through Goosle, so everything listed belongs to it. Other apps aren't ad-blocked until you stop.")
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedButton(onClick = onOpen) { Text("Open $appName") }
            Button(onClick = onStop) { Text("Stop and see results") }
        }
    }
}

@Composable
private fun ResultsView(prefs: Prefs, pkg: String, appName: String, onBack: () -> Unit, onRecheck: () -> Unit, activity: ComponentActivity) {
    var version by remember { mutableIntStateOf(0) }
    val entries = remember(pkg) { AdCheck.results(activity, pkg).orEmpty() }
    @Suppress("UNUSED_VARIABLE") val v = version
    val grouped = entries.groupBy { AdCheck.kind(it.domain, prefs) }

    fun block(d: String) {
        prefs.adBlockAllowedDomains = prefs.adBlockAllowedDomains - d
        prefs.adBlockExtraDomains = (prefs.adBlockExtraDomains + d).distinct()
        version++
    }
    fun allow(d: String) {
        prefs.adBlockExtraDomains = prefs.adBlockExtraDomains - d
        prefs.adBlockAllowedDomains = (prefs.adBlockAllowedDomains + d).distinct()
        version++
    }

    LazyColumn(Modifier.fillMaxSize()) {
        item { Header(appName) }
        item {
            val blocking = pkg !in prefs.adBlockExcludedApps
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Block this app's ads", fontWeight = FontWeight.SemiBold)
                    Text("Turn off if the app won't play without them", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(checked = blocking, onCheckedChange = { on ->
                    prefs.adBlockExcludedApps = if (on) prefs.adBlockExcludedApps - pkg else (prefs.adBlockExcludedApps + pkg).distinct()
                    if (prefs.adBlock) AdBlockService.restart(activity)
                    version++
                })
            }
            if (!prefs.adBlock) Note(
                "The ad blocker is off. Turn on “Ad blocker for all apps” on Goosle's main screen for these blocks to work.",
                Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
            )
            HorizontalDivider(color = MaterialTheme.colorScheme.outline)
        }
        section("Ad servers · blocked", grouped[AdCheck.Kind.BLOCKED].orEmpty(), "BLOCKED", "Allow", ::allow)
        section("Looks like ads · you decide", grouped[AdCheck.Kind.LIKELY_AD].orEmpty(), null, "Block", ::block)
        section("Used by the app · allowed", grouped[AdCheck.Kind.NEEDED].orEmpty(), "ALLOWED", "Block", ::block)
        item {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (entries.isEmpty()) Note("Nothing was recorded. Open the app while checking, and use it for a minute or two.")
                Note("Some ads come from the same servers as the app's videos. Those can't be blocked without breaking the app.")
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton(onClick = onBack) { Text("All apps") }
                    Button(onClick = onRecheck) { Text("Check again") }
                }
            }
        }
    }
}

private fun androidx.compose.foundation.lazy.LazyListScope.section(
    title: String, list: List<AdCheck.Entry>, tag: String?, action: String, onAction: (String) -> Unit,
) {
    if (list.isEmpty()) return
    item { Text(title, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 16.dp, top = 14.dp, bottom = 4.dp)) }
    items(list, key = { title + it.domain }) { e ->
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(e.domain, fontFamily = FontFamily.Monospace, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    listOfNotNull(AdCheck.network(e.domain), "${e.count}×").joinToString(" · "),
                    fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (tag != null) {
                Text(
                    tag, fontSize = 10.sp, fontWeight = FontWeight.Bold,
                    color = if (tag == "BLOCKED") Color.White else MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(end = 6.dp).clip(RoundedCornerShape(99.dp))
                        .background(if (tag == "BLOCKED") Color(0xFF111111) else MaterialTheme.colorScheme.surfaceVariant)
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                )
                TextButton(onClick = { onAction(e.domain) }) { Text(action, fontSize = 12.sp) }
            } else {
                Button(onClick = { onAction(e.domain) }) { Text(action) }
            }
        }
    }
}

@Composable
internal fun Note(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceVariant).padding(12.dp),
        fontSize = 13.sp,
    )
}

@Composable
internal fun GooseMark(sizeDp: Int) {
    Box(Modifier.size(sizeDp.dp).clip(RoundedCornerShape((sizeDp * 0.28f).dp)).background(Color(0xFF111111))) {
        // The icon drawing has a margin for launcher masks; enlarge it to fill the tile.
        Image(androidx.compose.ui.res.painterResource(R.drawable.goose), "Goosle", Modifier.fillMaxSize().scale(1.5f))
    }
}
