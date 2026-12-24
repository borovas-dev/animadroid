package com.borovas.animadroid.feature.details

import com.borovas.animadroid.core.model.Anime
import com.borovas.animadroid.core.model.AppSettings
import com.borovas.animadroid.core.model.DownloadController
import com.borovas.animadroid.core.model.DownloadItem
import com.borovas.animadroid.core.model.DownloadRepository
import com.borovas.animadroid.core.model.Episode
import com.borovas.animadroid.core.model.EpisodeProgress
import com.borovas.animadroid.core.model.LibraryRepository
import com.borovas.animadroid.core.model.SettingsRepository
import com.borovas.animadroid.core.model.StreamSet
import com.borovas.animadroid.core.model.TranslationMode
import com.borovas.animadroid.provider.api.AnimeProvider
import com.borovas.animadroid.provider.api.NoEpisodesYetException
import com.borovas.animadroid.provider.api.ProviderChain
import com.borovas.animadroid.provider.api.ProviderException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

private class FakeSettings(initial: AppSettings) : SettingsRepository {
    val state = MutableStateFlow(initial)
    override val settings = state
    override suspend fun update(transform: (AppSettings) -> AppSettings) { state.value = transform(state.value) }
}

private class FakeProvider(override val id: String, val list: () -> List<Episode>) : AnimeProvider {
    override val displayName = id
    override val contentLanguages = setOf("en")
    override suspend fun search(query: String, mode: TranslationMode) = emptyList<Anime>()
    override suspend fun episodes(anime: Anime, mode: TranslationMode) = list()
    override suspend fun streams(anime: Anime, episode: Episode, mode: TranslationMode): StreamSet = error("unused")
}

/** An implementation of [T] whose every method fails, to delegate the members a test does not need. */
private inline fun <reified T : Any> unused(): T =
    java.lang.reflect.Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, m, _ -> error("unexpected call: ${m.name}") } as T

private class FakeLibrary : LibraryRepository by unused() {
    override fun progressForAnime(providerId: String, animeId: String) = flowOf(emptyList<EpisodeProgress>())
    override fun isFavorite(providerId: String, animeId: String) = flowOf(false)
}

private class FakeDownloads : DownloadRepository by unused() {
    override fun forAnime(providerId: String, animeId: String) = flowOf(emptyMap<String, DownloadItem>())
}

@OptIn(ExperimentalCoroutinesApi::class)
class DetailsViewModelTest {
    @Before fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())
    @After fun tearDown() = Dispatchers.resetMain()

    private val anime = Anime("a", "main", "Announced Show", alternates = mapOf("alt" to "b"))

    private fun vm(main: () -> List<Episode>, alt: () -> List<Episode> = { emptyList() }, settings: AppSettings = AppSettings()): DetailsViewModel {
        val repo = FakeSettings(settings)
        val chain = ProviderChain(listOf(FakeProvider("main", main), FakeProvider("alt", alt)).associateBy { it.id }, repo)
        return DetailsViewModel(anime, chain, FakeLibrary(), repo, FakeDownloads(), unused<DownloadController>())
    }

    private suspend fun DetailsViewModel.loaded() = state.first { !it.loading }

    @Test fun unreleasedShowIsNotAnError() = runTest {
        val s = vm({ throw NoEpisodesYetException("none yet") }).loaded()
        assertTrue(s.notReleasedYet)
        assertNull(s.error)
        assertTrue(s.episodes.isEmpty())
    }

    @Test fun alternateWithEpisodesWinsOverUnreleased() = runTest {
        val s = vm({ throw NoEpisodesYetException("none yet") }, { listOf(Episode("1", "1")) }).loaded()
        assertFalse(s.notReleasedYet)
        assertEquals("alt", s.anime.providerId)
        assertEquals(1, s.episodes.size)
    }

    @Test fun unreleasedAlsoWithGeneratedDub() = runTest {
        val s = vm({ throw NoEpisodesYetException("none yet") }, settings = AppSettings(mode = TranslationMode.DUB, dubEnabled = true)).loaded()
        assertTrue(s.notReleasedYet)
        assertNull(s.error)
    }

    @Test fun otherFailuresStayErrorsAndRetryClearsUnreleased() = runTest {
        var failure: Exception? = NoEpisodesYetException("none yet")
        val vm = vm({ failure?.let { throw it }; listOf(Episode("1", "1")) })
        assertTrue(vm.loaded().notReleasedYet)
        failure = ProviderException("down")
        vm.reload()
        val s = vm.state.first { it.error != null }
        assertEquals("down", s.error)
        assertFalse(s.notReleasedYet)
        failure = null
        vm.reload()
        assertEquals(1, vm.state.first { it.episodes.isNotEmpty() }.episodes.size)
    }
}
