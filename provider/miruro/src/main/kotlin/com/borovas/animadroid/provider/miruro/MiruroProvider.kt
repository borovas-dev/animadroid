package com.borovas.animadroid.provider.miruro

import com.borovas.animadroid.core.model.Anime
import com.borovas.animadroid.core.model.Episode
import com.borovas.animadroid.core.model.StreamSet
import com.borovas.animadroid.core.model.StreamVariant
import com.borovas.animadroid.core.model.TranslationMode
import com.borovas.animadroid.core.network.ANI_CLI_USER_AGENT
import com.borovas.animadroid.core.network.CloudflareBlockedException
import com.borovas.animadroid.core.network.CloudflareDetector
import com.borovas.animadroid.core.remoteconfig.ProviderRemoteConfig
import com.borovas.animadroid.provider.api.AnimeProvider
import com.borovas.animadroid.provider.api.CloudflareChallengeException
import com.borovas.animadroid.provider.api.NoEpisodesYetException
import com.borovas.animadroid.provider.api.ProviderException
import com.borovas.animadroid.provider.common.HttpStatusException
import com.borovas.animadroid.provider.common.M3u8
import com.borovas.animadroid.provider.common.withMirrors
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Port of ani-cli v5.2 Miruro scraping (upstream pystardust/ani-cli#1993). Search hits carry cover, synopsis and
 * sub/dub episode counts, so [details] needs no extra request. Base URL(s) come from [config] on every request.
 */
class MiruroProvider(
    private val client: OkHttpClient,
    private val config: () -> ProviderRemoteConfig = { ProviderRemoteConfig.DEFAULT },
) : AnimeProvider {
    override val id = ID
    override val displayName = "Miruro"
    override val contentLanguages = setOf("en")
    override val gfwBlocked = false
    override val reportsDubAvailability = true
    override val priority = 0

    private fun bases() = config().mirrorsOr(listOf(DEFAULT_BASE_URL))

    /** AniList id -> Miruro id, for anime imported from ani-cli v5.2 history (`al:<anilist>` ids). */
    private val aliases = ConcurrentHashMap<String, Anime>()

    override suspend fun search(query: String, mode: TranslationMode): List<Anime> = searchHits(query).map { it.anime }

    private suspend fun searchHits(query: String): List<MiruroParsers.Hit> = withMirrors(bases()) { base ->
        val url = base.toHttpUrl().newBuilder().addPathSegment("search").addQueryParameter("q", query.trim()).build()
        MiruroParsers.parseSearchHits(get(url.toString()), ID)
    }

    /**
     * ani-cli v5.2 keys history on AniList ids only and re-resolves the provider id by searching the title
     * (`process_hist_entry`); do the same for imported `al:` ids. Other ids are returned unchanged.
     */
    private suspend fun resolve(anime: Anime): Anime {
        val al = MiruroParsers.anilistAlias(anime.id) ?: return anime
        aliases[al]?.let { return it }
        val hit = searchHits(anime.title).firstOrNull { it.anilistId == al }
            ?: throw ProviderException("'${anime.title}' (AniList $al) was not found on Miruro")
        return hit.anime.also { aliases[al] = it }
    }

    override suspend fun details(anime: Anime): Anime {
        if (MiruroParsers.anilistAlias(anime.id) == null) return anime
        val found = runCatching { resolve(anime) }.getOrNull() ?: return anime
        // Keep the imported id (progress rows are keyed on it); borrow everything else.
        return anime.copy(
            coverUrl = anime.coverUrl ?: found.coverUrl, synopsis = anime.synopsis ?: found.synopsis,
            subEpisodes = anime.subEpisodes ?: found.subEpisodes, dubEpisodes = anime.dubEpisodes ?: found.dubEpisodes,
            year = anime.year ?: found.year, malId = anime.malId ?: found.malId,
        )
    }

    override suspend fun episodes(anime: Anime, mode: TranslationMode): List<Episode> {
        val show = resolve(anime)
        return withMirrors(bases()) { base -> episodesAt(base, show, anime.dubEpisodes ?: show.dubEpisodes, mode) }
    }

    private suspend fun episodesAt(base: String, anime: Anime, dubCount: Int?, mode: TranslationMode): List<Episode> {
        val page = get(watchUrl(base, anime.id, "1"))
        val all = MiruroParsers.parseEpisodes(page)
        if (all.isEmpty()) {
            if (MiruroParsers.listsNoEpisodes(page)) throw NoEpisodesYetException("No episodes of ${anime.title} are out yet")
            throw ProviderException("No episodes found for ${anime.title}")
        }
        // Dub usually lags behind the sub release; cap to the dub count when the search hit knew it.
        return if (mode == TranslationMode.DUB && dubCount != null && dubCount > 0) all.take(dubCount) else all
    }

    override suspend fun streams(anime: Anime, episode: Episode, mode: TranslationMode): StreamSet {
        val show = resolve(anime).let { if (it.malId == null) it.copy(malId = anime.malId) else it }
        return withMirrors(bases()) { base -> streamsAt(base, show, episode, mode) }
    }

    private suspend fun streamsAt(base: String, anime: Anime, episode: Episode, mode: TranslationMode): StreamSet {
        val page = get(watchUrl(base, anime.id, episode.number))
        val type = if (mode == TranslationMode.DUB) "dub" else "sub"
        val sources = MiruroParsers.parseSources(page, dub = mode == TranslationMode.DUB)
        if (sources.isEmpty()) throw ProviderException("No sources found for $type, episode ${episode.number}")
        var lastError: Exception? = null
        for (source in sources) {
            try {
                streamSet(source, anime)?.let { return it }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // One dead server must not hide the next one (ani-cli: `|| continue`).
                lastError = e
            }
        }
        throw ProviderException("No playable $type source for episode ${episode.number} (${sources.size} tried)", lastError)
    }

    private suspend fun streamSet(source: MiruroParsers.Source, anime: Anime): StreamSet? {
        val headers = buildMap {
            source.referer?.let { put("Referer", it) }
            source.origin?.let { put("Origin", it) }
            put("User-Agent", ANI_CLI_USER_AGENT)
        }
        val (master, variants, audio) = if (source.isHls) {
            val text = get(source.url, headers)
            if (!text.contains("#EXTM3U")) return null
            val parsed = M3u8.parseMaster(text, source.url)
            // A media playlist (no variants) plays as-is: ani-cli `links="default >$url"`.
            Triple(source.url, parsed.variants.ifEmpty { listOf(StreamVariant(null, source.url)) }, parsed.externalAudioUrl)
        } else {
            Triple(null, listOf(StreamVariant(source.quality, source.url)), null)
        }
        return StreamSet(
            masterUrl = master,
            variants = variants,
            headers = headers,
            externalAudioUrl = audio,
            subtitles = source.subtitles,
            malId = anime.malId,
            intro = source.intro,
            outro = source.outro,
        )
    }

    private fun watchUrl(base: String, id: String, ep: String): String =
        base.toHttpUrl().newBuilder().addPathSegment("watch").addPathSegment(id).addPathSegment("x")
            .addQueryParameter("ep", ep).build().toString()

    private suspend fun get(url: String, headers: Map<String, String> = emptyMap()): String = withContext(Dispatchers.IO) {
        val req = Request.Builder().url(url).header("User-Agent", ANI_CLI_USER_AGENT)
            .apply { headers.forEach { (k, v) -> header(k, v) } }.build()
        try {
            client.newCall(req).execute().use { resp ->
                val text = resp.body.string()
                if (CloudflareDetector.isChallenge(resp.code, resp.headers) { text } ||
                    text.contains("<title>Just a moment", ignoreCase = true)) throw CloudflareChallengeException(url)
                if (!resp.isSuccessful) {
                    val status = HttpStatusException(resp.code, url)
                    throw ProviderException(status.message ?: "HTTP ${resp.code}", status)
                }
                text
            }
        } catch (e: CloudflareBlockedException) {
            throw CloudflareChallengeException(e.url)
        } catch (e: IOException) {
            throw ProviderException("Connection error: could not fetch $url (${e.message})", e)
        }
    }

    companion object {
        const val ID = "miruro"
        const val DEFAULT_BASE_URL = "https://miruro.cx"
    }
}
