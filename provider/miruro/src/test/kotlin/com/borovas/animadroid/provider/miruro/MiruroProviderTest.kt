package com.borovas.animadroid.provider.miruro

import com.borovas.animadroid.core.model.Anime
import com.borovas.animadroid.core.model.Episode
import com.borovas.animadroid.core.model.TranslationMode
import com.borovas.animadroid.core.network.CloudflareInterceptor
import com.borovas.animadroid.core.remoteconfig.ProviderRemoteConfig
import com.borovas.animadroid.provider.api.CloudflareChallengeException
import com.borovas.animadroid.provider.api.NoEpisodesYetException
import com.borovas.animadroid.provider.api.ProviderException
import kotlinx.coroutines.test.runTest
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class MiruroProviderTest {
    private lateinit var server: MockWebServer
    private val requests = java.util.concurrent.CopyOnWriteArrayList<RecordedRequest>()
    private var cloudflare = false
    private var watchPage: String? = null

    private fun origin() = server.url("/").toString().trimEnd('/')
    private fun res(name: String) = javaClass.classLoader!!.getResource(name)!!.readText().replace("ORIGIN", origin())
    private fun provider() = MiruroProvider(OkHttpClient.Builder().addInterceptor(CloudflareInterceptor()).build()) {
        ProviderRemoteConfig(baseUrls = listOf(origin()))
    }

    @Before fun setUp() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests += request
                if (cloudflare) return MockResponse.Builder().code(403).body("<title>Just a moment...</title>").build()
                fun ok(body: String) = MockResponse.Builder().code(200).body(body).build()
                val path = request.url.encodedPath
                return when {
                    path == "/search" -> ok(res("search.html"))
                    path.startsWith("/watch/") -> ok(watchPage ?: res("watch.html"))
                    path == "/p/master.m3u8" -> ok(res("master.m3u8"))
                    path == "/hard.m3u8" -> ok("#EXTM3U\n#EXTINF:4,\nseg0.ts\n")
                    else -> MockResponse.Builder().code(404).build() // dead server
                }
            }
        }
        server.start()
    }

    @After fun tearDown() = server.close()

    private val frieren = Anime("wHWR9m4VQ8GLW4GP9_ZTblQXn9f0phB8", MiruroProvider.ID, "Frieren", dubEpisodes = 2, malId = 52991)

    @Test fun searchSendsQ() = runTest {
        val list = provider().search(" frieren ", TranslationMode.SUB)
        assertEquals(2, list.size)
        assertEquals("frieren", requests.single().url.queryParameter("q"))
    }

    @Test fun episodesCapDubToKnownCount() = runTest {
        val p = provider()
        assertEquals(4, p.episodes(frieren, TranslationMode.SUB).size)
        assertEquals(listOf("1", "2"), p.episodes(frieren, TranslationMode.DUB).map { it.number })
        val req = requests.first()
        assertEquals("/watch/${frieren.id}/x", req.url.encodedPath)
        assertEquals("1", req.url.queryParameter("ep"))
    }

    @Test fun emptyEpisodeListMeansNotReleasedYet() = runTest {
        // Trimmed from the live page of an announced show.
        watchPage = "<script>__sveltekit_q1560v.resolve(4, () => [{episodes:[],currentEpisode:null,prevEpisode:null,nextEpisode:null}])</script>"
        val e = runCatching { provider().episodes(frieren, TranslationMode.SUB) }.exceptionOrNull()
        assertTrue("$e", e is NoEpisodesYetException)
    }

    @Test fun unreadableWatchPageIsAnErrorNotAnUnreleasedShow() = runTest {
        watchPage = "<html><body>new layout</body></html>"
        val e = runCatching { provider().episodes(frieren, TranslationMode.SUB) }.exceptionOrNull()
        assertTrue("$e", e is ProviderException && e !is NoEpisodesYetException)
    }

    @Test fun streamsSkipDeadServerAndCarryOriginHeaders() = runTest {
        val set = provider().streams(frieren, Episode("3.5", "3.5"), TranslationMode.SUB)
        assertEquals("3.5", requests.first().url.queryParameter("ep"))
        assertEquals("${origin()}/p/master.m3u8", set.masterUrl)
        assertEquals(listOf(1080, 360), set.variants.map { it.quality })
        assertEquals(origin(), set.headers["Origin"])
        assertEquals("${origin()}/", set.headers["Referer"])
        assertEquals(52991, set.malId)
        assertEquals(89.0, set.intro!!.endSec, 0.0)
        assertEquals("${origin()}/s/en.vtt", set.subtitles.first { it.isDefault }.url)
        val master = requests.first { it.url.encodedPath == "/p/master.m3u8" }
        assertEquals(origin(), master.headers["Origin"])
        assertEquals("${origin()}/", master.headers["Referer"])
        assertTrue(requests.any { it.url.encodedPath == "/dead/master.m3u8" })
    }

    @Test fun dubMp4IsSingleVariant() = runTest {
        val set = provider().streams(frieren, Episode("1", "1"), TranslationMode.DUB)
        assertNull(set.masterUrl)
        assertEquals(720, set.variants.single().quality)
        assertEquals("${origin()}/v/dub.mp4", set.variants.single().url)
        assertNull(set.headers["Origin"]?.takeIf { it != origin() })
    }

    @Test fun anilistHistoryIdIsResolvedByTitle() = runTest {
        val p = provider()
        val imported = Anime("al:154587", MiruroProvider.ID, "Frieren: Beyond Journey’s End")
        val eps = p.episodes(imported, TranslationMode.SUB)
        assertEquals(4, eps.size)
        assertEquals("/search", requests[0].url.encodedPath)
        assertEquals("/watch/wHWR9m4VQ8GLW4GP9_ZTblQXn9f0phB8/x", requests[1].url.encodedPath)
        // Resolution is cached: no second search.
        val set = p.streams(imported, eps[0], TranslationMode.SUB)
        assertEquals(1, requests.count { it.url.encodedPath == "/search" })
        assertEquals(52991, set.malId)
        val details = p.details(imported)
        assertEquals("al:154587", details.id)
        assertEquals("https://img.example/frieren.jpg", details.coverUrl)
    }

    @Test fun unknownAnilistIdFails() = runTest {
        try {
            provider().episodes(Anime("al:1", MiruroProvider.ID, "Frieren"), TranslationMode.SUB)
            fail("expected ProviderException")
        } catch (e: ProviderException) {
            assertTrue(e.message!!.contains("AniList 1"))
        }
    }

    @Test fun cloudflareChallengeSurfaces() = runTest {
        cloudflare = true
        try {
            provider().search("frieren", TranslationMode.SUB)
            fail("expected CloudflareChallengeException")
        } catch (_: CloudflareChallengeException) {
        }
    }
}
