package com.borovas.animadroid.provider.miruro

import com.borovas.animadroid.core.model.Anime
import com.borovas.animadroid.core.model.Episode
import com.borovas.animadroid.core.model.SkipInterval
import com.borovas.animadroid.core.model.SubtitleTrack

/**
 * Pure parsing helpers for Miruro (port of ani-cli v5.2 `miruro_search` / `miruro_episodes` / `miruro_media`).
 * The pages ship their data as SvelteKit hydration scripts; [JsLiteral] reads them, so hoisted variables
 * (`url:c`, `subtitles:d`, `skipTimes:a`) resolve where ani-cli's sed pipeline would drop them.
 */
internal object MiruroParsers {

    fun parseSearch(html: String, providerId: String): List<Anime> = parseSearchHits(html, providerId).map { it.anime }

    /** A search result plus its AniList id, which ani-cli v5.2 history (`al:<id>`) is keyed on. */
    data class Hit(val anime: Anime, val anilistId: String?)

    fun parseSearchHits(html: String, providerId: String): List<Hit> {
        val items = itemsList(html) ?: return emptyList()
        val seen = HashSet<String>()
        return items.mapNotNull { raw ->
            val item = raw as? Map<*, *> ?: return@mapNotNull null
            val id = item["id"] as? String ?: return@mapNotNull null
            val title = item["title"] as? Map<*, *>
            val name = (title?.get("english") as? String)?.takeIf { it.isNotBlank() }
                ?: (title?.get("romaji") as? String)?.takeIf { it.isNotBlank() }
                ?: return@mapNotNull null
            if (!seen.add(id)) return@mapNotNull null
            val external = item["external_ids"] as? Map<*, *>
            val counts = item["episode_counts"] as? Map<*, *>
            Hit(Anime(
                id = id,
                providerId = providerId,
                title = name,
                coverUrl = item["cover_url"] as? String,
                synopsis = (item["description"] as? String)?.takeIf { it.isNotBlank() },
                subEpisodes = counts?.int("sub") ?: item.int("episode_count"),
                dubEpisodes = counts?.int("dub"),
                year = item.int("season_year"),
                malId = (external?.get("mal") as? List<*>)?.firstOrNull()?.toString()?.toIntOrNull(),
            ), (external?.get("anilist") as? List<*>)?.firstOrNull()?.toString())
        }
    }

    private fun itemsList(html: String): List<*>? {
        // The search payload sits in the page's kit.start `data: [...]`, which is plain literals.
        var idx = html.indexOf("items:[")
        while (idx >= 0) {
            (JsLiteral.parseAt(html, idx + "items:".length) as? List<*>)?.let { return it }
            idx = html.indexOf("items:[", idx + 1)
        }
        return null
    }

    fun parseEpisodes(html: String): List<Episode> {
        val chunks = JsLiteral.svelteKitChunks(html)
        val list = chunks.firstNotNullOfOrNull { JsLiteral.findKey(it, "episodes") as? List<*> }
        val episodes = list.orEmpty().mapNotNull { raw ->
            val ep = raw as? Map<*, *> ?: return@mapNotNull null
            val n = (ep["number"] as? Double) ?: (ep["number"] as? String)?.toDoubleOrNull() ?: return@mapNotNull null
            val number = formatNumber(n)
            Episode(id = number, number = number, title = (ep["title"] as? String)?.takeIf { it.isNotBlank() })
        }
        if (episodes.isNotEmpty()) return episodes.distinctBy { it.number }.sortedBy { it.number.toDouble() }
        // Fallback: ani-cli's grep for `number:N` / `.number=N`.
        return Regex("""[,{;]number:(\d+(?:\.\d+)?)|\.number=(\d+(?:\.\d+)?)""").findAll(html)
            .map { m -> formatNumber((m.groupValues[1].ifEmpty { m.groupValues[2] }).toDouble()) }
            .distinct().sortedBy { it.toDouble() }.map { Episode(id = it, number = it) }.toList()
    }

    /** True when the page carries a readable but empty episode list (`episodes:[]`), as opposed to markup we cannot parse. */
    fun listsNoEpisodes(html: String): Boolean =
        JsLiteral.svelteKitChunks(html).any { (JsLiteral.findKey(it, "episodes") as? List<*>)?.isEmpty() == true }

    /** AniList id of an ani-cli v5.2 history id (`al:<anilist>` or `al:<anilist>:<rest>`), else null. */
    fun anilistAlias(id: String): String? =
        id.takeIf { it.startsWith("al:") }?.removePrefix("al:")?.substringBefore(':')?.takeIf { it.isNotEmpty() && it.all(Char::isDigit) }

    fun formatNumber(n: Double): String = if (n % 1.0 == 0.0) n.toLong().toString() else n.toString()

    /** One playable candidate: a stream of one server of one provider of the chosen track. */
    data class Source(
        val track: String,
        val provider: String,
        val server: String,
        val url: String,
        val isHls: Boolean,
        val quality: Int?,
        val referer: String?,
        val origin: String?,
        val subtitles: List<SubtitleTrack>,
        val intro: SkipInterval?,
        val outro: SkipInterval?,
    )

    /** Track kinds tried in order: soft subs first ("ssub"), then hard subs ("sub"); dub only for dub (ani-cli `_me_wanted`). */
    fun wantedTracks(dub: Boolean): List<String> = if (dub) listOf("dub") else listOf("ssub", "sub")

    /** Candidates for the first wanted track that has any, in page order (provider, then server, then stream). */
    fun parseSources(html: String, dub: Boolean): List<Source> {
        val tracks = JsLiteral.svelteKitChunks(html).firstNotNullOfOrNull { JsLiteral.findKey(it, "tracks") as? List<*> }
            ?: return emptyList()
        for (kind in wantedTracks(dub)) {
            val track = tracks.filterIsInstance<Map<*, *>>().firstOrNull { it["track"] == kind } ?: continue
            val out = ArrayList<Source>()
            for (p in (track["providers"] as? List<*>).orEmpty().filterIsInstance<Map<*, *>>()) {
                val provider = p["provider"] as? String ?: continue
                val subs = parseSubtitles(p["subtitles"])
                val (intro, outro) = parseSkipTimes(p["skipTimes"])
                for (s in (p["servers"] as? List<*>).orEmpty().filterIsInstance<Map<*, *>>()) {
                    val server = (s["server"] as? String)?.takeIf { it.isNotBlank() } ?: continue
                    val headers = s["headers"] as? Map<*, *>
                    val referer = (headers?.get("Referer") as? String)?.takeIf { it.isNotBlank() }
                    val origin = (headers?.get("Origin") as? String)?.takeIf { it.isNotBlank() }
                        ?: referer?.let { Regex("^(https?://[^/]+)").find(it)?.groupValues?.get(1) }
                    for (st in (s["streams"] as? List<*>).orEmpty().filterIsInstance<Map<*, *>>()) {
                        val url = (st["url"] as? String)?.takeIf { it.startsWith("http") } ?: continue
                        val format = st["format"] as? String
                        val isHls = format?.contains("hls") == true || (format == null && url.contains(".m3u8"))
                        val quality = (st["quality"] as? String)?.filter { it.isDigit() }?.toIntOrNull()
                            ?: (st["quality"] as? Double)?.toInt()
                        out += Source(kind, provider, server, url, isHls, quality, referer, origin, subs, intro, outro)
                    }
                }
            }
            if (out.isNotEmpty()) return out
        }
        return emptyList()
    }

    /** All subtitle tracks; English first (default English before other English), like ani-cli's English pick. */
    fun parseSubtitles(raw: Any?): List<SubtitleTrack> {
        val list = (raw as? List<*>).orEmpty().filterIsInstance<Map<*, *>>().mapNotNull { s ->
            val url = (s["file"] as? String)?.takeIf { it.startsWith("http") } ?: return@mapNotNull null
            val format = s["format"] as? String
            if (format != null && format != "vtt" && format != "srt" && format != "ass") return@mapNotNull null
            val label = s["label"] as? String
            SubtitleTrack(
                url = url, language = s["language"] as? String, label = label, isDefault = s["default"] == true,
                format = subtitleFormat(url, label, format),
            )
        }.distinctBy { it.url }
        val english = list.filter(::isEnglish)
        // Default first, signs-only ("Forced") last.
        val ordered = english.sortedWith(compareBy({ isForced(it) }, { !it.isDefault })) + (list - english.toSet())
        // Exactly one default: the first English track (or the provider's own default when there is no English).
        val pick = ordered.firstOrNull()?.takeIf(::isEnglish) ?: list.firstOrNull { it.isDefault }
        return ordered.map { it.copy(isDefault = it.url == pick?.url) }
    }

    private fun isForced(t: SubtitleTrack) = t.label?.contains("forced", ignoreCase = true) == true

    /**
     * The page says `format:"vtt"` for everything, but some hosts serve SRT/ASS behind image-looking URLs (`….jpeg`);
     * their label names the real format ("English (Full Subtitles / ASS / CR)"). Null when the URL extension is honest.
     */
    fun subtitleFormat(url: String, label: String?, declared: String?): String? {
        val ext = url.substringBefore('?').substringBefore('#').substringAfterLast('/').substringAfterLast('.', "").lowercase()
        if (ext in setOf("vtt", "srt", "ass", "ssa")) return null
        val tags = label.orEmpty().split('/', '(', ')', ',').map { it.trim().lowercase() }
        return when {
            "ass" in tags || "ssa" in tags -> "ass"
            "srt" in tags -> "srt"
            else -> declared?.lowercase() ?: "vtt"
        }
    }

    private fun isEnglish(t: SubtitleTrack): Boolean {
        val lang = t.language?.lowercase().orEmpty()
        return lang == "en" || lang == "eng" || lang == "english" || lang.startsWith("en-") ||
            t.label?.lowercase()?.startsWith("english") == true
    }

    fun parseSkipTimes(raw: Any?): Pair<SkipInterval?, SkipInterval?> {
        var intro: SkipInterval? = null
        var outro: SkipInterval? = null
        for (s in (raw as? List<*>).orEmpty().filterIsInstance<Map<*, *>>()) {
            val start = s["start"] as? Double ?: continue
            val end = s["end"] as? Double ?: continue
            if (end <= start || start < 0) continue
            when ((s["kind"] as? String)?.lowercase()) {
                "intro", "op", "opening" -> if (intro == null) intro = SkipInterval(start, end)
                "outro", "ed", "ending", "credits" -> if (outro == null) outro = SkipInterval(start, end)
            }
        }
        return intro to outro
    }

    private fun Map<*, *>.int(key: String): Int? = (this[key] as? Double)?.toInt()
}
