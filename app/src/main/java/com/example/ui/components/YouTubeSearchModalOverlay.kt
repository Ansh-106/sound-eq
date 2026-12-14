package com.example.ui.components

import android.graphics.Bitmap
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.R
import com.example.data.YouTubeAudioSearchClient
import com.example.data.YouTubeAudioTrack
import com.example.model.MixerDeckId
import com.example.model.YouTubeSearchTab
import com.example.ui.theme.LocalStudioColors
import com.example.viewmodel.SongMixerBetaViewModel
import java.util.Locale

/**
 * Instagram Notes-style modal dialog overlay for YouTube Audio discovery & preview in Song Mixer (Beta).
 *
 * Features:
 * - Rounded pill search bar + compact category pills (`For You`, `Trending`, `Saved`, `Recent`).
 * - Auto-loaded recommendations when opened with an empty query.
 * - `48.dp` rounded square thumbnails backed by a bounded 4 MB [YouTubeAudioSearchClient] LruCache.
 * - Tap-to-preview streaming audio with subtle 3-bar matte equalizer & docked bottom preview bar.
 * - Instant `Load 1` (cyan) / `Load 2` (pink) deck actions and bookmark persistence.
 */
@Composable
fun YouTubeSearchModalOverlay(
    query: String,
    results: List<YouTubeAudioTrack>,
    isSearching: Boolean,
    resolvingTrackId: String?,
    errorMessage: String?,
    isOffline: Boolean,
    onQueryChange: (String) -> Unit,
    onSearch: () -> Unit,
    onClear: () -> Unit,
    onLoadToDeck: (MixerDeckId, YouTubeAudioTrack, () -> Unit) -> Unit,
    onDismiss: () -> Unit,
    activeTab: YouTubeSearchTab = YouTubeSearchTab.FOR_YOU,
    savedTrackIds: Set<String> = emptySet(),
    previewTrack: YouTubeAudioTrack? = null,
    isPreviewLoading: Boolean = false,
    isPreviewPlaying: Boolean = false,
    previewError: String? = null,
    onOverlayOpened: () -> Unit = {},
    onOverlayClosed: () -> Unit = {},
    onSelectTab: (YouTubeSearchTab) -> Unit = {},
    onToggleSaveTrack: (YouTubeAudioTrack) -> Unit = {},
    onTogglePreviewTrack: (YouTubeAudioTrack) -> Unit = {},
    onTogglePreviewPlayPause: () -> Unit = {},
    expandedPlaylistId: String? = null,
    expandedPlaylistTracks: Map<String, List<YouTubeAudioTrack>> = emptyMap(),
    loadingPlaylistIds: Set<String> = emptySet(),
    onTogglePlaylistExpand: ((YouTubeAudioTrack) -> Unit)? = null
) {
    val studioColors = LocalStudioColors.current
    val deck1Color = MaterialTheme.colorScheme.primary
    val deck2Color = MaterialTheme.colorScheme.tertiary
    val isResolvingAny = !resolvingTrackId.isNullOrBlank()

    // Live binding fallback to SongMixerBetaViewModel when caller doesn't pass explicit playlist params
    val activeVm = SongMixerBetaViewModel.activeInstance
    val liveVmState = activeVm?.state?.collectAsStateWithLifecycle()?.value
    val effectiveExpandedPlaylistId = expandedPlaylistId ?: liveVmState?.expandedPlaylistId
    val effectiveExpandedTracks = if (expandedPlaylistTracks.isNotEmpty()) {
        expandedPlaylistTracks
    } else {
        liveVmState?.expandedPlaylistTracks ?: emptyMap()
    }
    val effectiveLoadingPlaylistIds = if (loadingPlaylistIds.isNotEmpty()) {
        loadingPlaylistIds
    } else {
        liveVmState?.loadingPlaylistIds ?: emptySet()
    }
    val effectiveTogglePlaylistExpand: (YouTubeAudioTrack) -> Unit = onTogglePlaylistExpand ?: { item ->
        activeVm?.togglePlaylistExpand(item)
    }

    val latestOnOverlayOpened by rememberUpdatedState(onOverlayOpened)
    val latestOnOverlayClosed by rememberUpdatedState(onOverlayClosed)
    val closeNotifiedRef = remember { java.util.concurrent.atomic.AtomicBoolean(false) }
    val notifyClosedOnce: () -> Unit = remember {
        {
            if (closeNotifiedRef.compareAndSet(false, true)) {
                latestOnOverlayClosed()
            }
        }
    }

    LaunchedEffect(Unit) {
        latestOnOverlayOpened()
    }
    DisposableEffect(Unit) {
        onDispose {
            notifyClosedOnce()
        }
    }

    Dialog(
        onDismissRequest = {
            notifyClosedOnce()
            onDismiss()
        },
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            color = MaterialTheme.colorScheme.surface,
            shape = RoundedCornerShape(16.dp),
            border = BorderStroke(1.dp, studioColors.cardBorder),
            modifier = Modifier
                .fillMaxWidth(0.94f)
                .widthIn(max = 760.dp)
                .fillMaxHeight(0.92f)
                .heightIn(max = 600.dp)
                .testTag("youtube_search_overlay")
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .fillMaxHeight()
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                // Header Row
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.mixer_online_search_title),
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        if (isOffline) {
                            Surface(
                                color = studioColors.bypassAmberContainer,
                                shape = RoundedCornerShape(6.dp),
                                border = BorderStroke(0.5.dp, studioColors.bypassAmber)
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.CloudOff,
                                        contentDescription = "Offline mode",
                                        tint = studioColors.bypassAmber,
                                        modifier = Modifier.size(12.dp)
                                    )
                                    Text(
                                        text = "OFFLINE",
                                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                        color = studioColors.bypassAmber
                                    )
                                }
                            }
                        }
                    }
                    IconButton(
                        onClick = {
                            notifyClosedOnce()
                            onDismiss()
                        },
                        modifier = Modifier.testTag("youtube_search_close_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = "Close YouTube Audio search"
                        )
                    }
                }

                // Rounded Pill Search Bar + Go Button
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = query,
                        onValueChange = onQueryChange,
                        shape = RoundedCornerShape(24.dp),
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Filled.Search,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp)
                            )
                        },
                        placeholder = {
                            Text(
                                text = stringResource(R.string.mixer_online_search_placeholder),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { onSearch() }),
                        trailingIcon = if (query.isNotEmpty()) {
                            {
                                IconButton(onClick = onClear) {
                                    Icon(
                                        imageVector = Icons.Filled.Close,
                                        contentDescription = "Clear search query"
                                    )
                                }
                            }
                        } else null,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("youtube_search_input")
                    )
                    Button(
                        onClick = onSearch,
                        enabled = !isSearching && query.isNotBlank(),
                        shape = RoundedCornerShape(24.dp),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("youtube_search_submit_button")
                    ) {
                        Text(
                            text = "Search",
                            style = MaterialTheme.typography.labelLarge
                        )
                    }
                }

                // Compact Instagram Notes-style Category Pill Tabs
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .testTag("youtube_tabs_row"),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    YouTubeSearchTab.entries.forEach { tab ->
                        val isSelected = activeTab == tab && query.isBlank()
                        Surface(
                            color = if (isSelected) deck1Color.copy(alpha = 0.2f) else MaterialTheme.colorScheme.surfaceVariant,
                            shape = RoundedCornerShape(20.dp),
                            border = BorderStroke(
                                width = if (isSelected) 1.dp else 0.5.dp,
                                color = if (isSelected) deck1Color else studioColors.cardBorder
                            ),
                            modifier = Modifier
                                .heightIn(min = 34.dp)
                                .clip(RoundedCornerShape(20.dp))
                                .clickable { onSelectTab(tab) }
                                .testTag("youtube_tab_${tab.id}")
                        ) {
                            Box(
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = tab.label,
                                    style = MaterialTheme.typography.labelMedium.copy(
                                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                                    ),
                                    color = if (isSelected) deck1Color else MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                }

                // Active Stream Extraction / Decode Banner
                if (isResolvingAny) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("youtube_resolving_banner"),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        LinearProgressIndicator(
                            modifier = Modifier.fillMaxWidth()
                        )
                        Text(
                            text = "Extracting & decoding YouTube audio stream…",
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                            color = deck1Color
                        )
                    }
                }

                // Inline Extraction/Search Error Banner (shown even when results remain visible)
                if (!errorMessage.isNullOrBlank() && results.isNotEmpty()) {
                    Surface(
                        color = studioColors.bypassAmberContainer,
                        shape = RoundedCornerShape(8.dp),
                        border = BorderStroke(0.5.dp, studioColors.bypassAmber),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("youtube_search_error_banner")
                    ) {
                        Text(
                            text = errorMessage,
                            style = MaterialTheme.typography.bodySmall,
                            color = studioColors.bypassAmber,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                        )
                    }
                }

                HorizontalDivider(thickness = 0.5.dp, color = studioColors.cardBorder)

                // Results / Status Area
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                ) {
                    when {
                        isSearching -> {
                            Column(
                                modifier = Modifier.align(Alignment.Center),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                CircularProgressIndicator(modifier = Modifier.size(28.dp), strokeWidth = 2.5.dp)
                                Text(
                                    text = if (query.isBlank()) {
                                        "Loading ${activeTab.label} picks…"
                                    } else {
                                        "Searching YouTube audio…"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        !errorMessage.isNullOrBlank() && results.isEmpty() -> {
                            Text(
                                text = errorMessage,
                                style = MaterialTheme.typography.bodyMedium,
                                color = studioColors.bypassAmber,
                                modifier = Modifier
                                    .align(Alignment.Center)
                                    .padding(16.dp)
                                    .testTag("youtube_search_error_text")
                            )
                        }
                        results.isEmpty() -> {
                            val emptyCopy = when {
                                query.isNotBlank() -> "No songs found for \"$query\". Try another title or artist."
                                activeTab == YouTubeSearchTab.SAVED -> "No saved songs yet. Tap the bookmark icon on any track to save it here."
                                activeTab == YouTubeSearchTab.RECENT -> "No recent songs yet. Tracks you preview or load onto a deck appear here."
                                else -> "Tap a song to preview audio or tap Load 1 / Load 2 to drop it straight onto a deck."
                            }
                            Text(
                                text = emptyCopy,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier
                                    .align(Alignment.Center)
                                    .padding(16.dp)
                                    .testTag("youtube_empty_state_text")
                            )
                        }
                        else -> {
                            LazyColumn(
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                                contentPadding = PaddingValues(vertical = 2.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .fillMaxHeight()
                                    .testTag("youtube_results_list")
                            ) {
                                items(results, key = { it.id }) { track ->
                                    val isThisResolving = resolvingTrackId == track.id
                                    val isThisPreviewing = previewTrack?.id == track.id
                                    val isSaved = savedTrackIds.contains(track.id)
                                    val isPlaylistExpanded = track.isPlaylist && effectiveExpandedPlaylistId == track.id
                                    val isPlaylistLoading = track.isPlaylist && effectiveLoadingPlaylistIds.contains(track.id)
                                    val childTracks = if (track.isPlaylist) effectiveExpandedTracks[track.id] else null

                                    Column(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        YouTubeTrackRow(
                                            track = track,
                                            isResolving = isThisResolving,
                                            isAnyResolving = isResolvingAny,
                                            isPreviewSelected = isThisPreviewing,
                                            isPreviewLoading = isThisPreviewing && isPreviewLoading,
                                            isPreviewPlaying = isThisPreviewing && isPreviewPlaying,
                                            isSaved = isSaved,
                                            isPlaylistExpanded = isPlaylistExpanded,
                                            isPlaylistLoading = isPlaylistLoading,
                                            deck1Color = deck1Color,
                                            deck2Color = deck2Color,
                                            cardBorder = studioColors.cardBorder,
                                            onTapRow = {
                                                if (track.isPlaylist) {
                                                    effectiveTogglePlaylistExpand(track)
                                                } else {
                                                    onTogglePreviewTrack(track)
                                                }
                                            },
                                            onToggleSave = { onToggleSaveTrack(track) },
                                            onLoadDeck1 = { onLoadToDeck(MixerDeckId.DECK_A, track, onDismiss) },
                                            onLoadDeck2 = { onLoadToDeck(MixerDeckId.DECK_B, track, onDismiss) }
                                        )

                                        if (track.isPlaylist) {
                                            AnimatedVisibility(
                                                visible = isPlaylistExpanded,
                                                enter = fadeIn() + expandVertically(),
                                                exit = fadeOut() + shrinkVertically()
                                            ) {
                                                PlaylistTracksDropdown(
                                                    parentTrack = track,
                                                    tracks = childTracks,
                                                    isLoading = isPlaylistLoading,
                                                    resolvingTrackId = resolvingTrackId,
                                                    isAnyResolving = isResolvingAny,
                                                    previewTrackId = previewTrack?.id,
                                                    isPreviewLoading = isPreviewLoading,
                                                    isPreviewPlaying = isPreviewPlaying,
                                                    deck1Color = deck1Color,
                                                    deck2Color = deck2Color,
                                                    cardBorder = studioColors.cardBorder,
                                                    onTapChildPreview = { child -> onTogglePreviewTrack(child) },
                                                    onLoadChildDeck1 = { child -> onLoadToDeck(MixerDeckId.DECK_A, child, onDismiss) },
                                                    onLoadChildDeck2 = { child -> onLoadToDeck(MixerDeckId.DECK_B, child, onDismiss) }
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // Docked Matte Bottom Preview Bar
                AnimatedVisibility(
                    visible = previewTrack != null,
                    enter = fadeIn() + expandVertically(),
                    exit = fadeOut() + shrinkVertically()
                ) {
                    val activePreview = previewTrack
                    if (activePreview != null) {
                        DockedPreviewBar(
                            track = activePreview,
                            isLoading = isPreviewLoading,
                            isPlaying = isPreviewPlaying,
                            errorText = previewError,
                            isResolvingAny = isResolvingAny,
                            deck1Color = deck1Color,
                            deck2Color = deck2Color,
                            cardBorder = studioColors.cardBorder,
                            amberColor = studioColors.bypassAmber,
                            onTogglePlayPause = onTogglePreviewPlayPause,
                            onLoadDeck1 = { onLoadToDeck(MixerDeckId.DECK_A, activePreview, onDismiss) },
                            onLoadDeck2 = { onLoadToDeck(MixerDeckId.DECK_B, activePreview, onDismiss) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun YouTubeTrackRow(
    track: YouTubeAudioTrack,
    isResolving: Boolean,
    isAnyResolving: Boolean,
    isPreviewSelected: Boolean,
    isPreviewLoading: Boolean,
    isPreviewPlaying: Boolean,
    isSaved: Boolean,
    isPlaylistExpanded: Boolean,
    isPlaylistLoading: Boolean,
    deck1Color: Color,
    deck2Color: Color,
    cardBorder: Color,
    onTapRow: () -> Unit,
    onToggleSave: () -> Unit,
    onLoadDeck1: () -> Unit,
    onLoadDeck2: () -> Unit
) {
    Surface(
        color = if (isPreviewSelected || isPlaylistExpanded) {
            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.95f)
        } else {
            MaterialTheme.colorScheme.surfaceVariant
        },
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(
            width = if (isResolving || isPreviewSelected || isPlaylistExpanded) 1.dp else 0.5.dp,
            color = when {
                isResolving || isPreviewSelected || isPlaylistExpanded -> deck1Color
                else -> cardBorder
            }
        ),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("youtube_track_row_${track.id}")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // Left + Center tappable area triggers playlist expand or instant audio preview
            Row(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(enabled = !isAnyResolving || track.isPlaylist, onClick = onTapRow)
                    .padding(vertical = 2.dp)
                    .testTag(
                        if (track.isPlaylist) "youtube_playlist_tap_${track.id}" else "youtube_preview_tap_${track.id}"
                    ),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                YouTubeThumbnailBox(
                    thumbnailUrl = track.thumbnailUrl,
                    contentDescription = "${track.title} album art",
                    size = 48.dp,
                    cornerRadius = 8.dp,
                    borderColor = if (isPreviewSelected || isPlaylistExpanded) deck1Color else cardBorder,
                    showPlayingOverlay = isPreviewPlaying && !track.isPlaylist,
                    accentColor = deck1Color
                )

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = track.title,
                            style = MaterialTheme.typography.titleSmall.copy(
                                fontWeight = if (isPreviewSelected || isPlaylistExpanded) FontWeight.Bold else FontWeight.Medium
                            ),
                            color = if (isPreviewSelected || isPlaylistExpanded) deck1Color else MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        if (track.isPlaylist) {
                            val badgeLabel = when {
                                track.playlistId != null && track.trackCountHint != null ->
                                    "PLAYLIST • ${track.trackCountHint}"
                                track.playlistId != null -> "PLAYLIST"
                                else -> "JUKEBOX"
                            }
                            Surface(
                                color = MaterialTheme.colorScheme.surface,
                                shape = RoundedCornerShape(4.dp),
                                border = BorderStroke(0.5.dp, if (isPlaylistExpanded) deck1Color else cardBorder),
                                modifier = Modifier.testTag("youtube_playlist_badge_${track.id}")
                            ) {
                                Text(
                                    text = badgeLabel,
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.Bold
                                    ),
                                    color = if (isPlaylistExpanded) deck1Color else MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                                )
                            }
                        } else {
                            when {
                                isPreviewLoading -> {
                                    CircularProgressIndicator(
                                        modifier = Modifier
                                            .size(13.dp)
                                            .testTag("youtube_preview_loading_${track.id}"),
                                        strokeWidth = 1.8.dp,
                                        color = deck1Color
                                    )
                                }
                                isPreviewPlaying -> {
                                    MiniEqualizerBars(
                                        barColor = deck1Color,
                                        modifier = Modifier
                                            .size(14.dp)
                                            .testTag("youtube_preview_eq_${track.id}")
                                    )
                                }
                            }
                        }
                    }

                    val metaSuffix = when {
                        track.isPlaylist && track.durationSec > 0 ->
                            "${formatSeconds(track.durationSec)} • Tap for songs"
                        track.isPlaylist -> "Tap for tracklist"
                        else -> formatSeconds(track.durationSec)
                    }
                    Text(
                        text = "${track.artist} • $metaSuffix",
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            if (isResolving || isPlaylistLoading) {
                CircularProgressIndicator(
                    modifier = Modifier
                        .size(20.dp)
                        .testTag(
                            if (isPlaylistLoading) "youtube_playlist_loading_${track.id}" else "youtube_track_resolving_${track.id}"
                        ),
                    strokeWidth = 2.dp
                )
            }

            // Bookmark Toggle (48dp touch target via IconButton)
            IconButton(
                onClick = onToggleSave,
                modifier = Modifier.testTag("youtube_bookmark_${track.id}")
            ) {
                Icon(
                    imageVector = if (isSaved) Icons.Filled.Bookmark else Icons.Outlined.BookmarkBorder,
                    contentDescription = if (isSaved) "Remove ${track.title} from Saved" else "Save ${track.title}",
                    tint = if (isSaved) deck1Color else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp)
                )
            }

            if (track.isPlaylist) {
                IconButton(
                    onClick = onTapRow,
                    modifier = Modifier.testTag("youtube_playlist_expand_${track.id}")
                ) {
                    Icon(
                        imageVector = if (isPlaylistExpanded) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
                        contentDescription = if (isPlaylistExpanded) "Collapse ${track.title} tracklist" else "Expand ${track.title} tracklist",
                        tint = if (isPlaylistExpanded) deck1Color else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(22.dp)
                    )
                }
            } else {
                OutlinedButton(
                    onClick = onLoadDeck1,
                    enabled = !isAnyResolving,
                    border = BorderStroke(1.dp, deck1Color),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = deck1Color),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("youtube_load_deck1_${track.id}")
                ) {
                    Text(
                        text = "Load 1",
                        style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace)
                    )
                }

                OutlinedButton(
                    onClick = onLoadDeck2,
                    enabled = !isAnyResolving,
                    border = BorderStroke(1.dp, deck2Color),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = deck2Color),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("youtube_load_deck2_${track.id}")
                ) {
                    Text(
                        text = "Load 2",
                        style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace)
                    )
                }
            }
        }
    }
}

@Composable
private fun PlaylistTracksDropdown(
    parentTrack: YouTubeAudioTrack,
    tracks: List<YouTubeAudioTrack>?,
    isLoading: Boolean,
    resolvingTrackId: String?,
    isAnyResolving: Boolean,
    previewTrackId: String?,
    isPreviewLoading: Boolean,
    isPreviewPlaying: Boolean,
    deck1Color: Color,
    deck2Color: Color,
    cardBorder: Color,
    onTapChildPreview: (YouTubeAudioTrack) -> Unit,
    onLoadChildDeck1: (YouTubeAudioTrack) -> Unit,
    onLoadChildDeck2: (YouTubeAudioTrack) -> Unit
) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(0.5.dp, cardBorder),
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp)
            .testTag("youtube_playlist_dropdown_${parentTrack.id}")
    ) {
        when {
            isLoading || tracks == null -> {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = deck1Color
                    )
                    Text(
                        text = "Loading songs inside \"${parentTrack.title}\"…",
                        style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            tracks.isEmpty() -> {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "No individual chapters found.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f)
                    )
                    if (parentTrack.playlistId == null) {
                        val directFullTrack = parentTrack.copy(isPlaylist = false)
                        OutlinedButton(
                            onClick = { onLoadChildDeck1(directFullTrack) },
                            enabled = !isAnyResolving,
                            border = BorderStroke(1.dp, deck1Color),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = deck1Color),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                        ) {
                            Text(
                                text = "Load 1",
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace)
                            )
                        }
                        OutlinedButton(
                            onClick = { onLoadChildDeck2(directFullTrack) },
                            enabled = !isAnyResolving,
                            border = BorderStroke(1.dp, deck2Color),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = deck2Color),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                        ) {
                            Text(
                                text = "Load 2",
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace)
                            )
                        }
                    }
                }
            }
            else -> {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp)
                ) {
                    tracks.forEachIndexed { index, child ->
                        val isChildPreviewing = previewTrackId == child.id
                        val isChildResolving = resolvingTrackId == child.id
                        PlaylistChildTrackRow(
                            trackNumber = index + 1,
                            track = child,
                            isResolving = isChildResolving,
                            isAnyResolving = isAnyResolving,
                            isPreviewSelected = isChildPreviewing,
                            isPreviewLoading = isChildPreviewing && isPreviewLoading,
                            isPreviewPlaying = isChildPreviewing && isPreviewPlaying,
                            deck1Color = deck1Color,
                            deck2Color = deck2Color,
                            cardBorder = cardBorder,
                            onTapPreview = { onTapChildPreview(child) },
                            onLoadDeck1 = { onLoadChildDeck1(child) },
                            onLoadDeck2 = { onLoadChildDeck2(child) }
                        )
                        if (index < tracks.lastIndex) {
                            HorizontalDivider(
                                thickness = 0.5.dp,
                                color = cardBorder.copy(alpha = 0.6f),
                                modifier = Modifier.padding(horizontal = 8.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PlaylistChildTrackRow(
    trackNumber: Int,
    track: YouTubeAudioTrack,
    isResolving: Boolean,
    isAnyResolving: Boolean,
    isPreviewSelected: Boolean,
    isPreviewLoading: Boolean,
    isPreviewPlaying: Boolean,
    deck1Color: Color,
    deck2Color: Color,
    cardBorder: Color,
    onTapPreview: () -> Unit,
    onLoadDeck1: () -> Unit,
    onLoadDeck2: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(if (isPreviewSelected) deck1Color.copy(alpha = 0.08f) else Color.Transparent)
            .padding(horizontal = 8.dp, vertical = 4.dp)
            .testTag("youtube_playlist_child_${track.id}"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .clip(RoundedCornerShape(6.dp))
                .clickable(enabled = !isAnyResolving, onClick = onTapPreview)
                .padding(horizontal = 4.dp, vertical = 4.dp)
                .testTag("youtube_playlist_child_preview_${track.id}"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = String.format(Locale.US, "%02d", trackNumber),
                style = MaterialTheme.typography.labelSmall.copy(
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold
                ),
                color = if (isPreviewSelected) deck1Color else MaterialTheme.colorScheme.onSurfaceVariant
            )

            YouTubeThumbnailBox(
                thumbnailUrl = track.thumbnailUrl,
                contentDescription = "${track.title} album art",
                size = 38.dp,
                cornerRadius = 6.dp,
                borderColor = if (isPreviewSelected) deck1Color else cardBorder,
                showPlayingOverlay = isPreviewPlaying,
                accentColor = deck1Color,
                modifier = Modifier.testTag("youtube_playlist_child_thumb_${track.id}")
            )

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(1.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = track.title,
                        style = MaterialTheme.typography.labelLarge.copy(
                            fontWeight = if (isPreviewSelected) FontWeight.Bold else FontWeight.Medium
                        ),
                        color = if (isPreviewSelected) deck1Color else MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    when {
                        isPreviewLoading -> {
                            CircularProgressIndicator(
                                modifier = Modifier.size(12.dp),
                                strokeWidth = 1.6.dp,
                                color = deck1Color
                            )
                        }
                        isPreviewPlaying -> {
                            MiniEqualizerBars(
                                barColor = deck1Color,
                                modifier = Modifier.size(13.dp)
                            )
                        }
                    }
                }
                val tsPart = if (track.startTimeSec > 0) "@ ${formatSeconds(track.startTimeSec)} • " else ""
                Text(
                    text = "${track.artist} • $tsPart${formatSeconds(track.durationSec)}",
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        if (isResolving) {
            CircularProgressIndicator(
                modifier = Modifier.size(16.dp),
                strokeWidth = 1.8.dp
            )
        }

        OutlinedButton(
            onClick = onLoadDeck1,
            enabled = !isAnyResolving,
            border = BorderStroke(1.dp, deck1Color),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = deck1Color),
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
            modifier = Modifier
                .defaultMinSize(minHeight = 48.dp)
                .testTag("youtube_playlist_child_load1_${track.id}")
        ) {
            Text(
                text = "Load 1",
                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace)
            )
        }

        OutlinedButton(
            onClick = onLoadDeck2,
            enabled = !isAnyResolving,
            border = BorderStroke(1.dp, deck2Color),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = deck2Color),
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
            modifier = Modifier
                .defaultMinSize(minHeight = 48.dp)
                .testTag("youtube_playlist_child_load2_${track.id}")
        ) {
            Text(
                text = "Load 2",
                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace)
            )
        }
    }
}

@Composable
private fun DockedPreviewBar(
    track: YouTubeAudioTrack,
    isLoading: Boolean,
    isPlaying: Boolean,
    errorText: String?,
    isResolvingAny: Boolean,
    deck1Color: Color,
    deck2Color: Color,
    cardBorder: Color,
    amberColor: Color,
    onTogglePlayPause: () -> Unit,
    onLoadDeck1: () -> Unit,
    onLoadDeck2: () -> Unit
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, cardBorder),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("youtube_preview_bar")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            YouTubeThumbnailBox(
                thumbnailUrl = track.thumbnailUrl,
                contentDescription = "${track.title} preview thumbnail",
                size = 40.dp,
                cornerRadius = 6.dp,
                borderColor = cardBorder,
                showPlayingOverlay = false,
                accentColor = deck1Color
            )

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(1.dp)
            ) {
                Text(
                    text = track.title,
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                val subtitle = when {
                    !errorText.isNullOrBlank() -> errorText
                    isLoading -> "Buffering preview…"
                    isPlaying -> "Previewing • ${track.artist}"
                    else -> "Paused • ${track.artist}"
                }
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                    color = if (!errorText.isNullOrBlank()) amberColor else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            IconButton(
                onClick = onTogglePlayPause,
                enabled = !isLoading,
                modifier = Modifier.testTag("youtube_preview_play_pause")
            ) {
                if (isLoading) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = deck1Color
                    )
                } else {
                    Icon(
                        imageVector = if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                        contentDescription = if (isPlaying) "Pause preview" else "Play preview",
                        tint = deck1Color
                    )
                }
            }

            OutlinedButton(
                onClick = onLoadDeck1,
                enabled = !isResolvingAny,
                border = BorderStroke(1.dp, deck1Color),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = deck1Color),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("youtube_preview_load_deck1")
            ) {
                Text(
                    text = "Load 1",
                    style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace)
                )
            }

            OutlinedButton(
                onClick = onLoadDeck2,
                enabled = !isResolvingAny,
                border = BorderStroke(1.dp, deck2Color),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = deck2Color),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("youtube_preview_load_deck2")
            ) {
                Text(
                    text = "Load 2",
                    style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace)
                )
            }
        }
    }
}

@Composable
private fun YouTubeThumbnailBox(
    thumbnailUrl: String?,
    contentDescription: String,
    size: Dp,
    cornerRadius: Dp,
    borderColor: Color,
    showPlayingOverlay: Boolean,
    accentColor: Color,
    modifier: Modifier = Modifier
) {
    val safeUrl = thumbnailUrl.orEmpty()
    val cachedInitial = remember(safeUrl) {
        if (safeUrl.isNotBlank()) YouTubeAudioSearchClient.getCachedThumbnail(safeUrl) else null
    }
    val bitmapState by produceState<Bitmap?>(initialValue = cachedInitial, key1 = safeUrl) {
        if (value == null && safeUrl.isNotBlank()) {
            value = YouTubeAudioSearchClient.fetchThumbnailBitmap(safeUrl)
        }
    }

    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(cornerRadius),
        border = BorderStroke(0.5.dp, borderColor),
        modifier = modifier
            .size(size)
            .clip(RoundedCornerShape(cornerRadius))
    ) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center
        ) {
            val bmp = bitmapState
            if (bmp != null && !bmp.isRecycled) {
                val imageBitmap = remember(bmp) { bmp.asImageBitmap() }
                Image(
                    bitmap = imageBitmap,
                    contentDescription = contentDescription,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Icon(
                    imageVector = Icons.Filled.MusicNote,
                    contentDescription = contentDescription,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(size * 0.45f)
                )
            }

            if (showPlayingOverlay) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.45f)),
                    contentAlignment = Alignment.Center
                ) {
                    MiniEqualizerBars(
                        barColor = accentColor,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
        }
    }
}

/**
 * Subtle matte 3-bar equalizer indicator (zero neon glow/blur).
 */
@Composable
private fun MiniEqualizerBars(
    barColor: Color,
    modifier: Modifier = Modifier
) {
    val transition = rememberInfiniteTransition(label = "preview_eq")
    val bar1 by transition.animateFloat(
        initialValue = 0.25f,
        targetValue = 0.95f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 420, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "eq_bar_1"
    )
    val bar2 by transition.animateFloat(
        initialValue = 0.85f,
        targetValue = 0.20f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 340, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "eq_bar_2"
    )
    val bar3 by transition.animateFloat(
        initialValue = 0.40f,
        targetValue = 0.90f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 500, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "eq_bar_3"
    )

    Canvas(modifier = modifier) {
        val barWidth = size.width * 0.22f
        val gap = (size.width - (barWidth * 3f)) / 2f
        val radius = CornerRadius(barWidth * 0.35f, barWidth * 0.35f)
        val heights = floatArrayOf(bar1, bar2, bar3)
        for (i in 0 until 3) {
            val h = (size.height * heights[i]).coerceAtLeast(2f)
            val left = i * (barWidth + gap)
            val top = size.height - h
            drawRoundRect(
                color = barColor,
                topLeft = Offset(left, top),
                size = Size(barWidth, h),
                cornerRadius = radius
            )
        }
    }
}

private fun formatSeconds(totalSec: Int): String {
    val safe = totalSec.coerceAtLeast(0)
    val mins = safe / 60
    val secs = safe % 60
    return String.format(Locale.US, "%d:%02d", mins, secs)
}
