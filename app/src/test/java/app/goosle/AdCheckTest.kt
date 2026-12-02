package app.goosle

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AdCheckTest {
    @Test fun spotsLikelyAdServers() {
        listOf("ads.example.com", "ad2.cdn-host.net", "vast.adserver-xyz.com", "track.app.io", "imasdk.googleapis.com", "my-banner-host.com")
            .forEach { assertTrue(it, AdCheck.looksLikeAd(it)) }
    }

    @Test fun leavesNormalServersAlone() {
        listOf("cdn.video-host.net", "api.wiianime.example", "headphones.example", "download.example.org", "roads.example")
            .forEach { assertFalse(it, AdCheck.looksLikeAd(it)) }
    }

    @Test fun namesKnownAdNetworks() {
        assertEquals("Google AdMob", AdCheck.network("googleads.g.doubleclick.net"))
        assertEquals("AppLovin", AdCheck.network("ms.applovin.com"))
        assertEquals(null, AdCheck.network("cdn.video-host.net"))
    }

    @Test fun parsesWildcardLists() {
        assertEquals(setOf("applovin.com", "ads.example.com"), Blocklist.parse("# HaGeZi\napplovin.com\n*.ads.example.com\n"))
    }

    @Test fun readsEpisodeSearches() {
        assertEquals("frieren" to 5, splitEpisode("frieren episode 5"))
        assertEquals("one piece" to 1000, splitEpisode("One Piece ep 1000").let { it.first.lowercase() to it.second })
        assertEquals("spy x family" to null, splitEpisode("spy x family"))
        assertEquals("86" to null, splitEpisode("86"))
    }
}
