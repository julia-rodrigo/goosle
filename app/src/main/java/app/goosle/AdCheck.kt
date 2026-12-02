package app.goosle

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * App ad check: records which servers one app looks up while you use it,
 * and sorts them into ad servers (blocked), likely ads (you decide) and the app's own servers.
 */
object AdCheck {
    class Entry(val domain: String, var count: Int)

    enum class Kind { BLOCKED, LIKELY_AD, NEEDED }

    private val live = ConcurrentHashMap<String, Entry>()
    @Volatile var liveBlocked = 0
        private set

    val checkingPackage get() = AdBlockService.checkingPackage
    val liveCount get() = live.size

    /** Called by the blocker for every lookup while an app is being checked. */
    fun seen(domain: String, blocked: Boolean) {
        val d = domain.lowercase().trimEnd('.')
        if (d.isEmpty()) return
        var isNew = false
        live.compute(d) { _, e -> (e ?: Entry(d, 0).also { isNew = true }).also { it.count++ } }
        if (isNew && blocked) liveBlocked++
    }

    fun start(ctx: Context, pkg: String) {
        live.clear()
        liveBlocked = 0
        AdBlockService.checkingPackage = pkg
        if (AdBlockService.status == "off") AdBlockService.start(ctx) else AdBlockService.restart(ctx)
    }

    /** Stops checking, saves the results, and puts the normal blocker back (if it's on). */
    fun stop(ctx: Context): String? {
        val pkg = AdBlockService.checkingPackage ?: return null
        AdBlockService.checkingPackage = null
        save(ctx, pkg, live.values.toList())
        AdBlockService.restart(ctx)
        return pkg
    }

    /* ---------------- results ---------------- */

    private fun file(ctx: Context, pkg: String) = File(File(ctx.filesDir, "adcheck").apply { mkdirs() }, "$pkg.json")

    private fun save(ctx: Context, pkg: String, entries: List<Entry>) {
        val arr = JSONArray()
        entries.sortedByDescending { it.count }.forEach { arr.put(JSONObject().put("d", it.domain).put("n", it.count)) }
        file(ctx, pkg).writeText(JSONObject().put("at", System.currentTimeMillis()).put("servers", arr).toString())
    }

    fun results(ctx: Context, pkg: String): List<Entry>? {
        val f = file(ctx, pkg)
        if (!f.exists()) return null
        return runCatching {
            val arr = JSONObject(f.readText()).getJSONArray("servers")
            (0 until arr.length()).map { arr.getJSONObject(it).let { o -> Entry(o.getString("d"), o.optInt("n", 1)) } }
        }.getOrNull()
    }

    fun kind(domain: String, prefs: Prefs): Kind = when {
        Blocklist.isAllowed(domain, prefs) -> Kind.NEEDED
        Blocklist.isBlocked(domain, prefs) -> Kind.BLOCKED
        looksLikeAd(domain) -> Kind.LIKELY_AD
        else -> Kind.NEEDED
    }

    private val AD_WORDS = setOf(
        "ad", "ads", "adserver", "adservice", "adservices", "adsrv", "adx", "advert", "adverts", "advertising", "adtech",
        "banner", "banners", "vast", "vpaid", "ima", "imasdk", "track", "tracking", "tracker", "pixel", "promo", "sponsor",
        "sponsored", "syndication", "doubleclick", "rtb", "bid", "bidder", "prebid", "mopub", "admob", "adnxs", "popads",
        "popunder", "clickadu", "propellerads", "monetize", "monetization", "interstitial", "rewarded", "impression", "impressions",
    )

    /** A guess from the server's name, for servers not on any list. */
    fun looksLikeAd(domain: String): Boolean {
        val labels = domain.lowercase().split('.', '-', '_')
        return labels.any { it in AD_WORDS || Regex("^ads?\\d+$").matches(it) }
    }

    /** A friendly name for well-known ad companies. */
    fun network(domain: String): String? {
        val d = domain.lowercase()
        return when {
            d.contains("doubleclick") || d.contains("googlesyndication") || d.contains("admob") || d.contains("googleadservices") -> "Google AdMob"
            d.contains("applovin") || d.contains("applvn") -> "AppLovin"
            d.contains("unityads") || d.contains("unity3d.com") -> "Unity Ads"
            d.contains("vungle") || d.contains("liftoff") -> "Vungle / Liftoff"
            d.contains("ironsrc") || d.contains("supersonicads") -> "ironSource"
            d.contains("chartboost") -> "Chartboost"
            d.contains("adcolony") -> "AdColony"
            d.contains("inmobi") -> "InMobi"
            d.contains("pangle") -> "Pangle (TikTok ads)"
            d.contains("mintegral") || d.contains("rayjump") -> "Mintegral"
            d.contains("fyber") || d.contains("inner-active") -> "Fyber"
            d.startsWith("an.facebook") || d.contains("audience-network") -> "Meta Audience Network"
            d.contains("moloco") -> "Moloco"
            else -> null
        }
    }
}
