package com.borovas.animadroid.provider.miruro

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MiruroParsersTest {
    private fun res(name: String) = javaClass.classLoader!!.getResource(name)!!.readText().replace("ORIGIN", "https://o.example")

    @Test fun jsLiteralReadsDevalueShapes() {
        val v = JsLiteral.parseAt("""x={a:1,"b c":'q\'s',n:-2.5e1,u:void 0,d:new Date(5),l:[1,,"é"],t:true}""", 2) as Map<*, *>
        assertEquals(1.0, v["a"])
        assertEquals("q's", v["b c"])
        assertEquals(-25.0, v["n"])
        assertNull(v["u"])
        assertNull(v["d"])
        assertEquals(listOf(1.0, null, "é"), v["l"])
        assertEquals(true, v["t"])
    }

    @Test fun jsLiteralRunsHoistingIife() {
        val html = """__sveltekit_z.resolve(1, () => (function(a,b,s){a.k="v";b[1]={x:s};return {a:a,b:b}}({},Array(2),"str")))"""
        val root = JsLiteral.svelteKitChunks(html).single() as Map<*, *>
        assertEquals(mapOf("k" to "v"), root["a"])
        assertEquals(listOf(null, mapOf("x" to "str")), root["b"])
    }

    @Test fun search() {
        val hits = MiruroParsers.parseSearchHits(res("search.html"), "miruro")
        assertEquals(2, hits.size) // duplicate id dropped
        val (frieren, al) = hits[0]
        assertEquals("wHWR9m4VQ8GLW4GP9_ZTblQXn9f0phB8", frieren.id)
        assertEquals("Frieren: Beyond Journey’s End", frieren.title)
        assertEquals("154587", al)
        assertEquals(52991, frieren.malId)
        assertEquals(28, frieren.subEpisodes)
        assertEquals(28, frieren.dubEpisodes)
        assertEquals(2023, frieren.year)
        assertEquals("https://img.example/frieren.jpg", frieren.coverUrl)
        assertTrue(frieren.synopsis!!.startsWith("The adventure is over but \"life\" goes on…\n"))
        // english:null falls back to romaji
        assertEquals("Sousou no Frieren 2nd Season", hits[1].anime.title)
        assertEquals(0, hits[1].anime.dubEpisodes)
    }

    @Test fun searchWithoutItemsIsEmpty() {
        assertTrue(MiruroParsers.parseSearch("<html>nothing</html>", "miruro").isEmpty())
    }

    @Test fun episodes() {
        val eps = MiruroParsers.parseEpisodes(res("watch.html"))
        assertEquals(listOf("1", "2", "3", "3.5"), eps.map { it.number })
        assertEquals(listOf("1", "2", "3", "3.5"), eps.map { it.id })
        assertEquals("The Journey's End", eps[0].title)
        assertNull(eps[3].title)
    }

    @Test fun episodesFallBackToRegex() {
        val eps = MiruroParsers.parseEpisodes("<script>junk a.number=2;{number:1,x:[{number:12.5}]</script>")
        assertEquals(listOf("1", "2", "12.5"), eps.map { it.number })
    }

    @Test fun subSourcesPreferSoftSubsAndResolveHoistedValues() {
        val sources = MiruroParsers.parseSources(res("watch.html"), dub = false)
        assertEquals(listOf("dead-1", "icarus-3-1"), sources.map { it.server })
        val ok = sources[1]
        assertEquals("ssub", ok.track)
        assertEquals("https://o.example/p/master.m3u8", ok.url) // `url:c`
        assertTrue(ok.isHls)
        assertEquals("https://o.example", ok.origin)
        assertEquals("https://o.example/", ok.referer)
        assertEquals("https://o.example", sources[0].origin) // derived from Referer
        assertEquals(0.0, ok.intro!!.startSec, 0.0)
        assertEquals(89.0, ok.intro!!.endSec, 0.0)
        assertEquals(1549.5, ok.outro!!.endSec, 0.0)
        // English first and the only default; non-subtitle files dropped.
        assertEquals(listOf("English", "English (2)", "Arabic"), ok.subtitles.map { it.label })
        assertEquals(listOf(true, false, false), ok.subtitles.map { it.isDefault })
    }

    @Test fun dubSources() {
        val s = MiruroParsers.parseSources(res("watch.html"), dub = true).single()
        assertEquals("dub", s.track)
        assertEquals(false, s.isHls)
        assertEquals(720, s.quality)
        assertEquals("https://o.example", s.origin)
        assertNull(s.intro)
    }

    @Test fun disguisedSubtitleFormatsComeFromTheLabel() {
        fun sub(label: String, file: String, default: Boolean = false) =
            mapOf("language" to "en", "label" to label, "file" to file, "format" to "vtt", "default" to default)
        val subs = MiruroParsers.parseSubtitles(listOf(
            sub("English (Forced / ASS / CR)", "https://h/a/1.jpeg"),
            sub("English (Full Subtitles / SRT / NF)", "https://h/a/2.jpeg"),
            sub("English", "https://h/a/3.jpeg", default = true),
            sub("English (2)", "https://h/s/eng.vtt"),
        ))
        assertEquals(listOf("English", "English (Full Subtitles / SRT / NF)", "English (2)", "English (Forced / ASS / CR)"), subs.map { it.label })
        assertEquals(listOf("vtt", "srt", null, "ass"), subs.map { it.format })
        assertEquals(listOf(true, false, false, false), subs.map { it.isDefault })
    }

    @Test fun anilistAlias() {
        assertEquals("154587", MiruroParsers.anilistAlias("al:154587"))
        assertEquals("154587", MiruroParsers.anilistAlias("al:154587:abc:52991"))
        assertNull(MiruroParsers.anilistAlias("one-piece-100"))
        assertNull(MiruroParsers.anilistAlias("al:"))
    }
}
