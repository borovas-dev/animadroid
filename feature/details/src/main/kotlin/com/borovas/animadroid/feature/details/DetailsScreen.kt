@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package com.borovas.animadroid.feature.details

import com.borovas.animadroid.core.designsystem.InteractiveItem
import com.borovas.animadroid.core.designsystem.R as DR
import androidx.compose.ui.res.stringResource
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CircularWavyProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.material3.CircularProgressIndicator
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.borovas.animadroid.core.model.DownloadItem
import com.borovas.animadroid.core.model.DownloadState
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import com.borovas.animadroid.core.designsystem.AnimadroidTheme
import com.borovas.animadroid.core.designsystem.ConnectedToggleGroup
import com.borovas.animadroid.core.designsystem.Cover
import com.borovas.animadroid.core.designsystem.EmptyState
import com.borovas.animadroid.core.designsystem.ErrorState
import com.borovas.animadroid.core.designsystem.SectionHeader
import com.borovas.animadroid.core.designsystem.SkeletonLoading
import com.borovas.animadroid.core.model.Anime
import com.borovas.animadroid.core.model.Episode
import com.borovas.animadroid.core.model.EpisodeProgress
import com.borovas.animadroid.core.model.TranslationMode

fun EntryProviderScope<NavKey>.detailsEntry(
    onBack: () -> Unit,
    onPlay: (anime: Anime, episodes: List<Episode>, index: Int) -> Unit,
    onCloudflare: (url: String) -> Unit,
    metadata: Map<String, Any> = emptyMap(),
) {
    entry<DetailsRoute>(metadata = metadata) { key ->
        val vm = hiltViewModel<DetailsViewModel, DetailsViewModel.Factory>(
            key = key.anime.providerId + key.anime.id,
            creationCallback = { it.create(key.anime) },
        )
        val state by vm.state.collectAsStateWithLifecycle()
        DetailsScreen(
            state = state,
            onBack = onBack,
            onToggleFavorite = vm::toggleFavorite,
            onModeChange = vm::setMode,
            onRetry = vm::reload,
            onPlay = { index -> onPlay(state.anime, state.episodes, index) },
            onCloudflare = onCloudflare,
            onDownload = vm::download,
            onPauseDownload = vm::pauseDownload,
            onResumeDownload = vm::resumeDownload,
            onCancelDownload = vm::cancelDownload,
            onDownloadRange = vm::downloadRange,
        )
    }
}

@Composable
fun DetailsScreen(
    state: DetailsUiState,
    onBack: () -> Unit,
    onToggleFavorite: () -> Unit,
    onModeChange: (TranslationMode) -> Unit,
    onRetry: () -> Unit,
    onPlay: (index: Int) -> Unit,
    onCloudflare: (String) -> Unit,
    modifier: Modifier = Modifier,
    onDownload: (Episode) -> Unit = {},
    onPauseDownload: (Episode) -> Unit = {},
    onResumeDownload: (Episode) -> Unit = {},
    onCancelDownload: (Episode) -> Unit = {},
    onDownloadRange: (fromIndex: Int, toIndex: Int) -> Unit = { _, _ -> },
) {
    val scroll = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val target = state.playTarget
    var showRange by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current
    val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    // Shows the download notification; downloads still run if the user declines.
    fun ensureNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
    Scaffold(
        modifier.nestedScroll(scroll.nestedScrollConnection),
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text(state.anime.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                subtitle = state.anime.year?.let { { Text(it.toString()) } },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.details_back_cd)) } },
                actions = {
                    if (state.episodes.isNotEmpty()) {
                        IconButton(onClick = { showRange = true }) { Icon(Icons.Rounded.Download, stringResource(R.string.details_download_episodes)) }
                    }
                    IconButton(onClick = onToggleFavorite) {
                        if (state.isFavorite) Icon(Icons.Rounded.Favorite, stringResource(R.string.details_remove_favorite), tint = MaterialTheme.colorScheme.primary)
                        else Icon(Icons.Rounded.FavoriteBorder, stringResource(R.string.details_add_favorite))
                    }
                },
                scrollBehavior = scroll,
            )
        },
        floatingActionButton = {
            if (target != null) {
                ExtendedFloatingActionButton(
                    onClick = { onPlay(target.index) },
                    icon = { Icon(Icons.Rounded.PlayArrow, null) },
                    text = { Text(stringResource(when (target.kind) { PlayTarget.Kind.PLAY -> R.string.details_play_ep; PlayTarget.Kind.CONTINUE -> R.string.details_continue_ep; PlayTarget.Kind.REPLAY -> R.string.details_replay_ep }, target.episode)) },
                )
            }
        },
    ) { pad ->
        LazyColumn(
            Modifier.fillMaxSize().padding(top = pad.calculateTopPadding()),
            contentPadding = PaddingValues(bottom = pad.calculateBottomPadding() + 96.dp),
        ) {
            item { Header(state) }
            if (state.availableModes.size > 1) item {
                ConnectedToggleGroup(
                    state.availableModes, state.mode, onModeChange, { it.name },
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
            if (state.noRecordedDub) item {
                Text(
                    stringResource(R.string.details_no_recorded_dub), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp),
                )
            }
            state.anime.synopsis?.takeIf { it.isNotBlank() }?.let { s -> item { Synopsis(s) } }
            item { SectionHeader(if (state.episodes.isEmpty()) stringResource(R.string.details_episodes) else stringResource(R.string.details_episodes_count, state.episodes.size)) }
            when {
                state.loading -> item { SkeletonLoading(Modifier.fillMaxWidth().height(160.dp)) }
                state.error != null -> item {
                    ErrorState(
                        state.error.ifBlank {
                            stringResource(when { state.cloudflareUrl != null -> DR.string.error_cloudflare; state.noProvider -> DR.string.error_no_provider; else -> R.string.details_load_failed })
                        },
                        onRetry = { if (state.cloudflareUrl != null) onCloudflare(state.cloudflareUrl) else onRetry() },
                        actionLabel = stringResource(if (state.cloudflareUrl != null) DR.string.verify_in_browser else DR.string.common_retry),
                        icon = if (state.cloudflareUrl != null) Icons.Rounded.Language else Icons.Rounded.Close,
                        modifier = Modifier.height(280.dp),
                    )
                }
                state.notReleasedYet -> item {
                    EmptyState(Icons.Rounded.PlayArrow, stringResource(R.string.details_not_released), stringResource(R.string.details_not_released_body), Modifier.height(240.dp))
                }
                state.episodes.isEmpty() -> item {
                    EmptyState(Icons.Rounded.PlayArrow, stringResource(R.string.details_no_episodes), stringResource(R.string.details_no_episodes_body, state.mode.name), Modifier.height(240.dp))
                }
                else -> items(state.episodes, key = { it.id }) { ep ->
                    val index = state.episodes.indexOf(ep)
                    EpisodeRow(
                        ep, state.progress[ep.number], state.downloads[ep.number], onClick = { onPlay(index) },
                        onDownload = { ensureNotificationPermission(); onDownload(ep) },
                        onPause = { onPauseDownload(ep) }, onResume = { onResumeDownload(ep) }, onCancel = { onCancelDownload(ep) },
                    )
                }
            }
        }
    }
    if (showRange) {
        RangeDialog(
            count = state.episodes.size,
            onConfirm = { from, to -> showRange = false; ensureNotificationPermission(); onDownloadRange(from, to) },
            onDismiss = { showRange = false },
        )
    }
}

@Composable
private fun RangeDialog(count: Int, onConfirm: (Int, Int) -> Unit, onDismiss: () -> Unit) {
    var from by rememberSaveable { mutableStateOf("1") }
    var to by rememberSaveable { mutableStateOf(count.toString()) }
    val f = from.toIntOrNull()
    val t = to.toIntOrNull()
    val valid = f != null && t != null && f in 1..count && t in f..count
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.details_download_episodes)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.details_range_body, count), style = MaterialTheme.typography.bodyMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedTextField(
                        from, { from = it.filter(Char::isDigit).take(5) }, Modifier.weight(1f), label = { Text(stringResource(R.string.details_range_from)) }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    )
                    OutlinedTextField(
                        to, { to = it.filter(Char::isDigit).take(5) }, Modifier.weight(1f), label = { Text(stringResource(R.string.details_range_to)) }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    )
                }
            }
        },
        confirmButton = { TextButton(enabled = valid, onClick = { onConfirm(f!! - 1, t!! - 1) }) { Text(stringResource(DR.string.common_download)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(DR.string.common_cancel)) } },
    )
}

@Composable
private fun Header(state: DetailsUiState) {
    Box(Modifier.fillMaxWidth().height(260.dp), contentAlignment = Alignment.Center) {
        Cover(state.anime.coverUrl, null, Modifier.fillMaxSize().blur(36.dp).alpha(0.45f), ContentScale.Crop)
        Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Cover(
                state.anime.coverUrl, state.anime.title,
                Modifier.width(140.dp).aspectRatio(2f / 3f).clip(RoundedCornerShape(28.dp)),
            )
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                val a = state.anime
                a.subEpisodes?.let { Text(stringResource(R.string.details_sub_episodes, it), style = MaterialTheme.typography.labelLarge) }
                a.dubEpisodes?.let { Text(stringResource(R.string.details_dub_episodes, it), style = MaterialTheme.typography.labelLarge) }
                Text(a.providerId, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun Synopsis(text: String) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp).animateContentSize()) {
        Text(
            text, style = MaterialTheme.typography.bodyMedium,
            maxLines = if (expanded) Int.MAX_VALUE else 4, overflow = TextOverflow.Ellipsis,
        )
        TextButton(onClick = { expanded = !expanded }) { Text(stringResource(if (expanded) R.string.details_show_less else R.string.details_read_more)) }
    }
}

@Composable
private fun EpisodeRow(
    ep: Episode,
    progress: EpisodeProgress?,
    download: DownloadItem?,
    onClick: () -> Unit,
    onDownload: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onCancel: () -> Unit,
) {
    val finished = progress?.isFinished == true
    InteractiveItem(onClick, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), shape = RoundedCornerShape(20.dp)) {
    Card(
        Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (finished) MaterialTheme.colorScheme.surfaceContainerLow else MaterialTheme.colorScheme.surfaceContainerHigh,
        ),
    ) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                val realTitle = ep.title?.trim()?.takeIf { it.isNotEmpty() && !it.isGenericEpisodeLabel(ep.number) }
                Text(
                    if (realTitle != null) "${ep.number}. $realTitle" else stringResource(R.string.details_episode_n, ep.number),
                    style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
                if (finished) Text(stringResource(R.string.details_watched), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                else if (progress != null && progress.fraction > 0f) Text(
                    stringResource(R.string.details_percent_watched, (progress.fraction * 100).toInt()),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (progress != null && !finished && progress.fraction > 0f) {
                    LinearWavyProgressIndicator(progress = { progress.fraction }, modifier = Modifier.fillMaxWidth())
                }
            }
            DownloadButton(download, onDownload, onPause, onResume, onCancel)
            if (finished) Icon(Icons.Rounded.CheckCircle, stringResource(R.string.details_watched), tint = MaterialTheme.colorScheme.primary)
            else Icon(Icons.Rounded.PlayArrow, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    }
}

/** Per-episode download state: idle / queued / progress (tap to pause) / paused (tap to resume) / done / failed (tap to retry). */
@Composable
private fun DownloadButton(item: DownloadItem?, onDownload: () -> Unit, onPause: () -> Unit, onResume: () -> Unit, onCancel: () -> Unit) {
    when (item?.state) {
        null -> IconButton(onClick = onDownload) { Icon(Icons.Rounded.Download, stringResource(R.string.details_download_episode)) }
        DownloadState.QUEUED -> IconButton(onClick = onCancel) {
            Box(contentAlignment = Alignment.Center) {
                CircularWavyProgressIndicator(Modifier.width(28.dp).height(28.dp))
                Icon(Icons.Rounded.Close, stringResource(R.string.details_cancel_queued), Modifier.width(12.dp).height(12.dp))
            }
        }
        DownloadState.DOWNLOADING -> IconButton(onClick = onPause) {
            Box(contentAlignment = Alignment.Center) {
                CircularWavyProgressIndicator(progress = { item.percent }, modifier = Modifier.width(28.dp).height(28.dp))
                Icon(Icons.Rounded.Pause, stringResource(R.string.details_pause_download), Modifier.width(12.dp).height(12.dp))
            }
        }
        DownloadState.PAUSED -> IconButton(onClick = onResume) {
            Box(contentAlignment = Alignment.Center) {
                CircularProgressIndicator(progress = { item.percent }, modifier = Modifier.width(28.dp).height(28.dp), strokeWidth = 3.dp)
                Icon(Icons.Rounded.PlayArrow, stringResource(R.string.details_resume_download), Modifier.width(14.dp).height(14.dp))
            }
        }
        DownloadState.COMPLETED -> Icon(
            Icons.Rounded.DownloadDone, stringResource(R.string.details_downloaded), Modifier.padding(12.dp), tint = MaterialTheme.colorScheme.primary,
        )
        DownloadState.FAILED -> IconButton(onClick = onDownload) {
            Icon(Icons.Rounded.Refresh, stringResource(R.string.details_download_failed_retry), tint = MaterialTheme.colorScheme.error)
        }
    }
}

/** True for placeholder titles like "Episode 1", "Ep. 1" or just the number. */
internal fun String.isGenericEpisodeLabel(number: String): Boolean {
    val t = trim().lowercase().removeSuffix(".")
    return t == number.lowercase() || Regex("""(episode|ep\.?)\s*#?\s*${Regex.escape(number.lowercase())}""").matches(t)
}

private val sampleAnime = Anime(
    "1", "hianime", "Frieren: Beyond Journey's End",
    synopsis = "The demon king has been defeated, and the victorious hero party returns home. The elf mage Frieren then sets out on a new journey to understand humans better and to fulfil a final promise.",
    subEpisodes = 28, dubEpisodes = 28, year = 2023,
)

@Preview(showBackground = true, heightDp = 800)
@Composable
private fun DetailsPreview() = AnimadroidTheme(dynamicColor = false) {
    val eps = (1..12).map { Episode("e$it", it.toString(), if (it % 3 == 0) "A title that is fairly long" else null) }
    DetailsScreen(
        DetailsUiState(
            sampleAnime, episodes = eps, loading = false, isFavorite = true,
            progress = mapOf(
                "1" to EpisodeProgress("hianime", "1", "1", 1300, 1400, 1),
                "2" to EpisodeProgress("hianime", "1", "2", 500, 1400, 2),
            ),
        ),
        {}, {}, {}, {}, {}, {},
    )
}

@Preview(showBackground = true)
@Composable
private fun DetailsLoadingPreview() = AnimadroidTheme(dynamicColor = false) {
    DetailsScreen(DetailsUiState(sampleAnime), {}, {}, {}, {}, {}, {})
}
