package com.iptvapp.ui.home

import com.iptvapp.R
import com.iptvapp.util.enableTvFocusHighlight
import com.iptvapp.util.isLargeScreenDevice
import androidx.appcompat.app.AlertDialog
import com.iptvapp.data.repository.XtreamRepository
import com.iptvapp.sync.CastBox
import com.iptvapp.sync.CastRelayManager
import com.iptvapp.sync.CastSendResult
import com.iptvapp.ui.player.CastQrScanActivity
import javax.inject.Inject

import android.app.Activity
import android.content.Intent
import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import androidx.core.content.ContextCompat
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.EditText
import android.widget.Toast
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.updateLayoutParams
import androidx.core.view.updatePadding
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.tabs.TabLayout
import com.iptvapp.databinding.ActivityHomeBinding
import com.iptvapp.ui.guide.GuideAdapter
import com.iptvapp.ui.guide.ReminderTune
import com.iptvapp.ui.player.MultiViewActivity
import com.iptvapp.ui.player.PlayerActivity
import com.iptvapp.ui.settings.SettingsActivity
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import com.iptvapp.ui.onboarding.FeatureTourDialog
import com.iptvapp.update.UpdateChecker
import com.iptvapp.data.local.PreferencesManager
import com.iptvapp.data.local.entities.ChannelEntity
import com.iptvapp.data.local.entities.CategoryEntity
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import com.iptvapp.ui.guide.ChannelTimerScheduler
import com.iptvapp.ui.series.SeriesDetailActivity
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@AndroidEntryPoint
@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
class HomeActivity : com.iptvapp.ui.MktvActivity(), com.iptvapp.remote.RemoteControlHooks.Tuner, com.iptvapp.ui.guide.GuidePreview.Host {

    private var searchDebounceJob: kotlinx.coroutines.Job? = null
    private var openPlayerJob: kotlinx.coroutines.Job? = null
    /** Copies of a channel the small player left because they failed. */
    private val miniLeft = com.iptvapp.ui.player.LeftSources()
    /** When the full screen player was opened for live TV; none on its way since this screen went out of sight. */
    private var playerOpenedAtMs = -com.iptvapp.ui.player.StreamSlot.OPENS_WITHIN_MS
    private var playerOpenedUrl = ""
    // Not private: FeatureTourDialog/SpotlightTourController reads real tab/button views from
    // this binding to point the spotlight tour at actual on-screen UI.
    lateinit var binding: ActivityHomeBinding

    // Kept in sync by a dedicated collector below — mergedCategoriesToSynthetic() reads this
    // synchronously (it's called from inside onCategoryClick's own collector, not a suspend
    // context) to sort favorited merged categories to the top, same as Live categories.
    private var mergedFavoriteCategoryKeys: Set<String> = emptySet()
    // Hidden categories in Providers > Movies/Series — kept in sync by a collector the same
    // way mergedFavoriteCategoryKeys is, for the two modes independently.
    private var hiddenMergedVodCategoryKeys: Set<String> = emptySet()
    private var hiddenMergedSeriesCategoryKeys: Set<String> = emptySet()
    // Pure display state (which mode is currently revealing its hidden categories) — not in
    // HomeViewModel since, unlike isViewingMergedVodFavorites, this changes zero data-fetching,
    // only which already-fetched rows get rendered.
    private var showingHiddenVodCategories = false
    private var showingHiddenSeriesCategories = false

    // ─── Bulk-select state ───────────────────────────────────────────────────
    private val bulkSelectedIds = mutableSetOf<Int>()
    private var bulkSelectMode = false
    // Category bulk-hide (Providers > Movies/Series) — same checkbox-per-row shape as channel
    // bulk-select above, scoped "$serverIndex:$categoryId" keys instead of streamIds. Same 8s
    // idle popup as channels too (Hide Selected / Unselect All), not an auto-commit — hiding
    // removes categories from the list entirely, so nothing happens without an explicit choice.
    private val bulkSelectedCategoryIds = mutableSetOf<String>()
    private var categoryBulkSelectMode = false
    private var categoryBulkSelectIsSeries = false
    private val bulkSelectCategoryIdleRunnable = Runnable {
        if (categoryBulkSelectMode && bulkSelectedCategoryIds.isNotEmpty()) {
            val isSeries = categoryBulkSelectIsSeries
            showBulkSelectIdlePrompt(
                count = bulkSelectedCategoryIds.size,
                onMoveToFavorites = {
                    val keys = bulkSelectedCategoryIds.toSet()
                    if (isSeries) viewModel.bulkHideMergedSeriesCategories(keys)
                    else viewModel.bulkHideMergedVodCategories(keys)
                    Toast.makeText(this, "${keys.size} categories hidden", Toast.LENGTH_SHORT).show()
                    clearBulkSelectionCategories(isSeries)
                },
                onUnselectAll = { clearBulkSelectionCategories(isSeries) },
                itemLabel = "category",
                actionLabel = "Hide Selected"
            )
        }
    }

    private fun clearBulkSelectionCategories(isSeries: Boolean) {
        bulkSelectedCategoryIds.clear()
        categoryBulkSelectMode = false
        bulkSelectHandler.removeCallbacks(bulkSelectCategoryIdleRunnable)
        categoryAdapter.submitBulkSelection(emptySet())
        if (isSeries) {
            categoryAdapter.submitList(mergedSeriesCategoriesToSynthetic(viewModel.mergedSeriesCategories.value))
        } else {
            categoryAdapter.submitList(mergedVodCategoriesToSynthetic(viewModel.mergedVodCategories.value))
        }
    }
    // Once bulk-select is on (long-press one channel to start), a plain tap on any other
    // channel just adds/removes it from the selection instead of playing it — no more
    // long-pressing every single one. 8s of no further taps prompts with a Snackbar
    // (Move to Favorites / Unselect All) rather than silently auto-committing — the user
    // wants to review the selection before it's acted on, not have it happen automatically.
    private val bulkSelectHandler = Handler(Looper.getMainLooper())
    private val bulkSelectIdleRunnable = Runnable {
        if (bulkSelectMode && bulkSelectedIds.isNotEmpty()) {
            showBulkSelectIdlePrompt(
                count = bulkSelectedIds.size,
                onMoveToFavorites = {
                    viewModel.bulkAddFavorites(bulkSelectedIds.toList())
                    Toast.makeText(this, "Added ${bulkSelectedIds.size} channels to favorites", Toast.LENGTH_SHORT).show()
                    clearBulkSelection()
                },
                onUnselectAll = { clearBulkSelection() },
                onHide = {
                    val count = bulkSelectedIds.size
                    viewModel.bulkHideChannels(bulkSelectedIds.toList())
                    Toast.makeText(this, "$count channels hidden", Toast.LENGTH_SHORT).show()
                    clearBulkSelection()
                }
            )
        }
    }
    // Merged-channel equivalent of the bulk-select state above — same shape, "$serverIndex:
    // $streamId" keys instead of bare streamIds (see MergedChannelAdapter.keyOf).
    private val bulkSelectedMergedKeys = mutableSetOf<String>()
    private var bulkSelectMergedMode = false
    private val bulkSelectMergedIdleRunnable = Runnable {
        if (bulkSelectMergedMode && bulkSelectedMergedKeys.isNotEmpty()) {
            showBulkSelectIdlePrompt(
                count = bulkSelectedMergedKeys.size,
                onMoveToFavorites = {
                    viewModel.bulkAddMergedFavorites(bulkSelectedMergedKeys.toSet())
                    Toast.makeText(this, "Added ${bulkSelectedMergedKeys.size} channels to favorites", Toast.LENGTH_SHORT).show()
                    clearBulkSelectionMerged()
                },
                onUnselectAll = { clearBulkSelectionMerged() },
                onHide = { commitBulkHideMerged() }
            )
        }
    }

    private fun clearBulkSelectionMerged() {
        bulkSelectedMergedKeys.clear()
        bulkSelectMergedMode = false
        bulkSelectHandler.removeCallbacks(bulkSelectMergedIdleRunnable)
        mergedChannelAdapter.submitBulkSelection(emptySet())
        updateBulkSelectUi()
    }

    private fun commitBulkHideMerged() {
        val count = bulkSelectedMergedKeys.size
        val items = bulkSelectedMergedKeys.mapNotNull { key ->
            val (serverIndex, streamId) = key.split(":", limit = 2)
            viewModel.mergedChannels.value.firstOrNull { it.serverIndex == serverIndex.toInt() && it.streamId == streamId.toInt() }
        }
        viewModel.bulkHideMergedChannels(items)
        Toast.makeText(this, "$count channels hidden", Toast.LENGTH_SHORT).show()
        clearBulkSelectionMerged()
    }

    // Live tab bulk-select (LiveChannelAdapter combines primary + every merged provider into
    // one list) — keyed by LiveChannelRow.id ("primary:$streamId" or "$serverIndex:$streamId"),
    // dispatched to the right favorite call per row based on which one is actually selected.
    private val bulkSelectedLiveIds = mutableSetOf<String>()
    private var bulkSelectLiveMode = false
    private val bulkSelectLiveIdleRunnable = Runnable {
        if (bulkSelectLiveMode && bulkSelectedLiveIds.isNotEmpty()) {
            showBulkSelectIdlePrompt(
                count = bulkSelectedLiveIds.size,
                onMoveToFavorites = { commitBulkLiveFavorites() },
                onUnselectAll = { clearBulkSelectionLive() }
            )
        }
    }

    // Shown 8s after the last selection tap in any bulk-select mode (primary/merged/unified
    // Live) — two explicit buttons rather than an auto-commit or a swipe-to-dismiss-means-
    // something gesture, so nothing happens to the selection until the user actually picks one.
    // Tapping outside just dismisses the dialog without touching the selection, same as
    // showMoveToFolderDialog's existing "cancel-by-tap-outside keeps selection" precedent —
    // the idle timer simply re-fires after another 8s of inactivity.
    // Central bar/button updater for every bulk-select flow — called after any selection
    // start/add/remove/clear. Favorites/primary-channels and the combined Live tab share the
    // generic bulkSelectBar (they had no existing strip to put a button in); Providers reuses
    // its own providersModeRow strip instead, per explicit request, since that's already visible
    // there. Exactly one of these can be active at a time in practice (only one tab/list is ever
    // being interacted with), so first-match-wins is fine.
    private fun updateBulkSelectUi() {
        // Reorder mode reuses the same bar (per explicit request) but doesn't fit Quadruple's
        // shape at all — no selection count, no "select all," Cancel would mean "discard the
        // drags," not "clear a selection set." Handled as its own early branch instead of forcing
        // it through the bulk-select Quadruple mechanism below. Driven by the adapter's own
        // showDragHandles (flipped immediately on Done/Cancel) rather than favoritesReorderMode
        // (which stays true a little longer — see exitFavoritesReorderMode's kdoc) so the bar
        // itself disappears right away even while the save is still finishing in the background.
        if (combinedFavoriteAdapter.showDragHandles) {
            binding.btnProvidersSelectAll?.visibility = View.GONE
            binding.bulkSelectBar?.visibility = View.VISIBLE
            binding.tvBulkSelectCount?.text = "Reordering favorites"
            binding.btnBulkSelectAll?.visibility = View.GONE
            binding.btnBulkSelectHide?.visibility = View.GONE
            binding.btnBulkSelectDone?.visibility = View.VISIBLE
            binding.btnBulkSelectDone?.setOnClickListener { exitFavoritesReorderMode(save = true) }
            binding.btnBulkSelectCancel?.setOnClickListener { exitFavoritesReorderMode(save = false) }
            return
        }
        binding.btnBulkSelectAll?.visibility = View.VISIBLE
        binding.btnProvidersSelectAll?.visibility =
            if ((providersMode == ProvidersMode.LIVE && bulkSelectMergedMode && bulkSelectedMergedKeys.isNotEmpty()) ||
                (providersMode == ProvidersMode.MOVIES && bulkSelectMergedVodMode && bulkSelectedMergedVodKeys.isNotEmpty()) ||
                (providersMode == ProvidersMode.SERIES && bulkSelectMergedSeriesMode && bulkSelectedMergedSeriesKeys.isNotEmpty()))
                View.VISIBLE else View.GONE
        binding.btnProvidersSelectAll?.setOnClickListener {
            when (providersMode) {
                ProvidersMode.LIVE -> {
                    bulkSelectedMergedKeys.addAll(viewModel.mergedChannels.value.map { "${it.serverIndex}:${it.streamId}" })
                    mergedChannelAdapter.submitBulkSelection(bulkSelectedMergedKeys.toSet())
                    bulkSelectHandler.removeCallbacks(bulkSelectMergedIdleRunnable)
                    bulkSelectHandler.postDelayed(bulkSelectMergedIdleRunnable, 8000)
                }
                ProvidersMode.MOVIES -> {
                    bulkSelectedMergedVodKeys.addAll(viewModel.mergedVod.value.map { "${it.serverIndex}:${it.streamId}" })
                    mergedVodAdapter.submitBulkSelection(bulkSelectedMergedVodKeys.toSet())
                    bulkSelectHandler.removeCallbacks(bulkSelectMergedVodIdleRunnable)
                    bulkSelectHandler.postDelayed(bulkSelectMergedVodIdleRunnable, 8000)
                }
                ProvidersMode.SERIES -> {
                    bulkSelectedMergedSeriesKeys.addAll(viewModel.mergedSeries.value.map { "${it.serverIndex}:${it.seriesId}" })
                    mergedSeriesAdapter.submitBulkSelection(bulkSelectedMergedSeriesKeys.toSet())
                    bulkSelectHandler.removeCallbacks(bulkSelectMergedSeriesIdleRunnable)
                    bulkSelectHandler.postDelayed(bulkSelectMergedSeriesIdleRunnable, 8000)
                }
            }
            Toast.makeText(this, "Selected all", Toast.LENGTH_SHORT).show()
            updateBulkSelectUi()
        }

        val state: Quadruple? = when {
            bulkSelectMode && bulkSelectedIds.isNotEmpty() -> Quadruple(
                bulkSelectedIds.size,
                { bulkSelectedIds.addAll(viewModel.channels.value.map { it.streamId }); channelAdapter.submitBulkSelection(bulkSelectedIds.toSet()) },
                {
                    viewModel.bulkAddFavorites(bulkSelectedIds.toList())
                    Toast.makeText(this, "Added ${bulkSelectedIds.size} channels to favorites", Toast.LENGTH_SHORT).show()
                    clearBulkSelection()
                },
                hide = {
                    val count = bulkSelectedIds.size
                    viewModel.bulkHideChannels(bulkSelectedIds.toList())
                    Toast.makeText(this, "$count channels hidden", Toast.LENGTH_SHORT).show()
                    clearBulkSelection()
                },
                cancel = { clearBulkSelection() }
            )
            bulkSelectLiveMode && bulkSelectedLiveIds.isNotEmpty() -> Quadruple(
                bulkSelectedLiveIds.size,
                { bulkSelectedLiveIds.addAll(liveChannelAdapter.currentList.map { it.id }); liveChannelAdapter.submitBulkSelection(bulkSelectedLiveIds.toSet()) },
                { commitBulkLiveFavorites() },
                hide = { commitBulkLiveHide() },
                cancel = { clearBulkSelectionLive() }
            )
            bulkSelectSeriesMode && bulkSelectedSeriesIds.isNotEmpty() -> Quadruple(
                bulkSelectedSeriesIds.size,
                { bulkSelectedSeriesIds.addAll(viewModel.series.value.map { it.seriesId }); seriesAdapter.submitBulkSelection(bulkSelectedSeriesIds.toSet()) },
                {
                    viewModel.bulkHideSeries(bulkSelectedSeriesIds.toList())
                    Toast.makeText(this, "${bulkSelectedSeriesIds.size} shows hidden", Toast.LENGTH_SHORT).show()
                    clearBulkSelectionSeries()
                },
                { clearBulkSelectionSeries() }
            )
            bulkSelectWatchingMode && bulkSelectedWatchingKeys.isNotEmpty() -> Quadruple(
                bulkSelectedWatchingKeys.size,
                {
                    val allKeys = viewModel.continueWatching.value.map { "v:${it.streamId}" } +
                        viewModel.inProgressSeries.value.map { "s:${it.series.seriesId}" }
                    bulkSelectedWatchingKeys.addAll(allKeys)
                    watchingAdapter.submitBulkSelection(bulkSelectedWatchingKeys.toSet())
                },
                { commitBulkClearWatching() },
                { clearBulkSelectionWatching() }
            )
            bulkSelectFavoritesMode && bulkSelectedFavoriteIds.isNotEmpty() -> Quadruple(
                bulkSelectedFavoriteIds.size,
                {
                    bulkSelectedFavoriteIds.addAll(combinedFavoriteAdapter.currentList.map { it.id })
                    combinedFavoriteAdapter.submitBulkSelection(bulkSelectedFavoriteIds.toSet())
                },
                { commitBulkRemoveFavorites() },
                { clearBulkSelectionFavorites() }
            )
            // Providers' three merged bulk-select modes (Live/Movies/Series) previously had no
            // Done/Cancel bar at all in either orientation — btnProvidersSelectAll's own
            // visibility (below) was wired up, but nothing showed these three states here, so the
            // only way to finish was the 8s idle popup (bulkSelectMergedIdleRunnable and friends)
            // or manually deselecting everything. done maps to each mode's idle-popup primary
            // action (Add to Favorites for channels, Hide for VOD/Series, matching what tapping
            // "the" obvious button already did via the popup) so Done behaves the same as it
            // always eventually would have, just without waiting 8 seconds for it.
            bulkSelectMergedMode && bulkSelectedMergedKeys.isNotEmpty() -> Quadruple(
                bulkSelectedMergedKeys.size,
                {
                    bulkSelectedMergedKeys.addAll(viewModel.mergedChannels.value.map { "${it.serverIndex}:${it.streamId}" })
                    mergedChannelAdapter.submitBulkSelection(bulkSelectedMergedKeys.toSet())
                },
                {
                    viewModel.bulkAddMergedFavorites(bulkSelectedMergedKeys.toSet())
                    Toast.makeText(this, "Added ${bulkSelectedMergedKeys.size} channels to favorites", Toast.LENGTH_SHORT).show()
                    clearBulkSelectionMerged()
                },
                { clearBulkSelectionMerged() },
                hide = { commitBulkHideMerged() }
            )
            bulkSelectMergedVodMode && bulkSelectedMergedVodKeys.isNotEmpty() -> Quadruple(
                bulkSelectedMergedVodKeys.size,
                {
                    bulkSelectedMergedVodKeys.addAll(viewModel.mergedVod.value.map { "${it.serverIndex}:${it.streamId}" })
                    mergedVodAdapter.submitBulkSelection(bulkSelectedMergedVodKeys.toSet())
                },
                {
                    val items = bulkSelectedMergedVodKeys.mapNotNull { key ->
                        val (serverIndex, streamId) = key.split(":", limit = 2)
                        viewModel.mergedVod.value.firstOrNull { it.serverIndex == serverIndex.toInt() && it.streamId == streamId.toInt() }
                    }
                    viewModel.bulkHideMergedVod(items)
                    Toast.makeText(this, "${bulkSelectedMergedVodKeys.size} movies hidden", Toast.LENGTH_SHORT).show()
                    clearBulkSelectionMergedVod()
                },
                { clearBulkSelectionMergedVod() }
            )
            bulkSelectMergedSeriesMode && bulkSelectedMergedSeriesKeys.isNotEmpty() -> Quadruple(
                bulkSelectedMergedSeriesKeys.size,
                {
                    bulkSelectedMergedSeriesKeys.addAll(viewModel.mergedSeries.value.map { "${it.serverIndex}:${it.seriesId}" })
                    mergedSeriesAdapter.submitBulkSelection(bulkSelectedMergedSeriesKeys.toSet())
                },
                {
                    val items = bulkSelectedMergedSeriesKeys.mapNotNull { key ->
                        val (serverIndex, seriesId) = key.split(":", limit = 2)
                        viewModel.mergedSeries.value.firstOrNull { it.serverIndex == serverIndex.toInt() && it.seriesId == seriesId.toInt() }
                    }
                    viewModel.bulkHideMergedSeries(items)
                    Toast.makeText(this, "${bulkSelectedMergedSeriesKeys.size} shows hidden", Toast.LENGTH_SHORT).show()
                    clearBulkSelectionMergedSeries()
                },
                { clearBulkSelectionMergedSeries() }
            )
            else -> null
        }
        if (state == null) {
            binding.bulkSelectBar?.visibility = View.GONE
            return
        }
        binding.bulkSelectBar?.visibility = View.VISIBLE
        binding.tvBulkSelectCount?.text = "${state.count} selected"
        // btnBulkSelectAll would duplicate btnProvidersSelectAll for the three merged Providers
        // modes (both would just call the same selectAll) — hidden here so only the
        // Providers-specific one shows for those, keeping the original one-button-per-mode design
        // instead of showing two "Select All"s side by side.
        val isProvidersMergedMode = bulkSelectMergedMode || bulkSelectMergedVodMode || bulkSelectMergedSeriesMode
        binding.btnBulkSelectAll?.visibility = if (isProvidersMergedMode) View.GONE else View.VISIBLE
        binding.btnBulkSelectAll?.setOnClickListener {
            state.selectAll()
            Toast.makeText(this, "Selected all", Toast.LENGTH_SHORT).show()
            updateBulkSelectUi()
        }
        binding.btnBulkSelectDone?.setOnClickListener { state.done() }
        if (state.hide != null) {
            binding.btnBulkSelectHide?.visibility = View.VISIBLE
            binding.btnBulkSelectHide?.setOnClickListener { state.hide.invoke() }
        } else {
            binding.btnBulkSelectHide?.visibility = View.GONE
        }
        binding.btnBulkSelectCancel?.setOnClickListener { state.cancel() }
    }

    // hide is only set for channel modes (primary/Live-tab) — see the button's own kdoc in
    // activity_home.xml for why Favorites/Series/VOD bulk-select don't get a second action here.
    // Kept last (with a default) so every existing 4-positional-arg call site (count, selectAll,
    // done, cancel) still binds correctly without needing hide named at every call site.
    private data class Quadruple(val count: Int, val selectAll: () -> Unit, val done: () -> Unit, val cancel: () -> Unit, val hide: (() -> Unit)? = null)

    private fun showBulkSelectIdlePrompt(
        count: Int, onMoveToFavorites: () -> Unit, onUnselectAll: () -> Unit,
        itemLabel: String = "channel", actionLabel: String = "Move to Favorites",
        onHide: (() -> Unit)? = null
    ) {
        // Channel modes now offer Favorite AND Hide — a standard AlertDialog only has 3 button
        // slots (positive/negative/neutral) and "Keep Selecting" already occupies one, so a 4th
        // real action needs setItems instead of the positive/negative button pair VOD/Series
        // (2 actions only) still use below.
        if (onHide != null) {
            AlertDialog.Builder(this)
                .setTitle("$count $itemLabel${if (count == 1) "" else "s"} selected")
                .setItems(arrayOf(actionLabel, "Hide Selected", "Unselect All", "Keep Selecting")) { _, which ->
                    when (which) {
                        0 -> onMoveToFavorites()
                        1 -> onHide()
                        2 -> onUnselectAll()
                    }
                }
                .show()
            return
        }
        AlertDialog.Builder(this)
            .setTitle("$count $itemLabel${if (count == 1) "" else "s"} selected")
            .setPositiveButton(actionLabel) { _, _ -> onMoveToFavorites() }
            .setNegativeButton("Unselect All") { _, _ -> onUnselectAll() }
            .setNeutralButton("Keep Selecting", null)
            .show()
    }

    // Bulk-hide flows (primary series, merged series, merged VOD) select via plain tap-to-toggle
    // rather than a per-item menu — a SECOND long-press while already selecting (instead of
    // toggling that one item again) offers this instead, since there's nowhere else in that flow
    // to reach "select everything" from.
    private fun showBulkSelectAllMenu(itemLabel: String, onSelectAll: () -> Unit, onDeselectAll: () -> Unit) {
        AlertDialog.Builder(this)
            .setItems(arrayOf("Select All $itemLabel", "Deselect All", "Cancel")) { _, which ->
                when (which) {
                    0 -> onSelectAll()
                    1 -> onDeselectAll()
                }
            }
            .show()
    }

    private fun commitBulkLiveFavorites() {
        val primaryIds = bulkSelectedLiveIds
            .filter { it.startsWith("primary:") }
            .mapNotNull { it.substringAfter("primary:").toIntOrNull() }
        val mergedKeys = bulkSelectedLiveIds.filterNot { it.startsWith("primary:") }.toSet()
        if (primaryIds.isNotEmpty()) viewModel.bulkAddFavorites(primaryIds)
        if (mergedKeys.isNotEmpty()) viewModel.bulkAddMergedFavorites(mergedKeys)
        Toast.makeText(this, "Added ${bulkSelectedLiveIds.size} channels to favorites", Toast.LENGTH_SHORT).show()
        clearBulkSelectionLive()
    }

    private fun commitBulkLiveHide() {
        val count = bulkSelectedLiveIds.size
        val primaryIds = bulkSelectedLiveIds
            .filter { it.startsWith("primary:") }
            .mapNotNull { it.substringAfter("primary:").toIntOrNull() }
        val mergedKeys = bulkSelectedLiveIds.filterNot { it.startsWith("primary:") }.toSet()
        if (primaryIds.isNotEmpty()) viewModel.bulkHideChannels(primaryIds)
        if (mergedKeys.isNotEmpty()) {
            // LiveChannelRow already carries the full MergedChannelEntity (unlike the Providers
            // tab's drilldown, viewModel.mergedChannels isn't populated here at all — this list
            // comes from liveChannelAdapter's own currentList instead) so resolve keys against
            // that, not the (wrong, silently-empty) viewModel.mergedChannels.value.
            val items = liveChannelAdapter.currentList.mapNotNull { it.mergedChannel }
                .filter { "${it.serverIndex}:${it.streamId}" in mergedKeys }
            viewModel.bulkHideMergedChannels(items)
        }
        Toast.makeText(this, "$count channels hidden", Toast.LENGTH_SHORT).show()
        clearBulkSelectionLive()
    }

    private fun clearBulkSelectionLive() {
        bulkSelectedLiveIds.clear()
        bulkSelectLiveMode = false
        bulkSelectHandler.removeCallbacks(bulkSelectLiveIdleRunnable)
        liveChannelAdapter.submitBulkSelection(emptySet())
        updateBulkSelectUi()
    }

    // Series bulk-hide (checkbox mode) — primary and merged tracked separately since they're
    // different adapters/entities, but share the same 8s-idle-popup shape as channel bulk-hide.
    private val bulkSelectedSeriesIds = mutableSetOf<Int>()
    private var bulkSelectSeriesMode = false
    private val bulkSelectSeriesIdleRunnable = Runnable {
        if (bulkSelectSeriesMode && bulkSelectedSeriesIds.isNotEmpty()) {
            showBulkSelectIdlePrompt(
                count = bulkSelectedSeriesIds.size,
                onMoveToFavorites = {
                    viewModel.bulkHideSeries(bulkSelectedSeriesIds.toList())
                    Toast.makeText(this, "${bulkSelectedSeriesIds.size} shows hidden", Toast.LENGTH_SHORT).show()
                    clearBulkSelectionSeries()
                },
                onUnselectAll = { clearBulkSelectionSeries() },
                itemLabel = "show",
                actionLabel = "Hide Selected"
            )
        }
    }

    private fun clearBulkSelectionSeries() {
        bulkSelectedSeriesIds.clear()
        bulkSelectSeriesMode = false
        bulkSelectHandler.removeCallbacks(bulkSelectSeriesIdleRunnable)
        seriesAdapter.submitBulkSelection(emptySet())
        updateBulkSelectUi()
    }

    private val bulkSelectedMergedSeriesKeys = mutableSetOf<String>()
    private var bulkSelectMergedSeriesMode = false
    private val bulkSelectMergedSeriesIdleRunnable = Runnable {
        if (bulkSelectMergedSeriesMode && bulkSelectedMergedSeriesKeys.isNotEmpty()) {
            showBulkSelectIdlePrompt(
                count = bulkSelectedMergedSeriesKeys.size,
                onMoveToFavorites = {
                    val items = bulkSelectedMergedSeriesKeys.mapNotNull { key ->
                        val (serverIndex, seriesId) = key.split(":", limit = 2)
                        viewModel.mergedSeries.value.firstOrNull { it.serverIndex == serverIndex.toInt() && it.seriesId == seriesId.toInt() }
                    }
                    viewModel.bulkHideMergedSeries(items)
                    Toast.makeText(this, "${bulkSelectedMergedSeriesKeys.size} shows hidden", Toast.LENGTH_SHORT).show()
                    clearBulkSelectionMergedSeries()
                },
                onUnselectAll = { clearBulkSelectionMergedSeries() },
                itemLabel = "show",
                actionLabel = "Hide Selected"
            )
        }
    }

    private fun clearBulkSelectionMergedSeries() {
        bulkSelectedMergedSeriesKeys.clear()
        bulkSelectMergedSeriesMode = false
        bulkSelectHandler.removeCallbacks(bulkSelectMergedSeriesIdleRunnable)
        mergedSeriesAdapter.submitBulkSelection(emptySet())
        updateBulkSelectUi()
    }

    // Merged VOD bulk-hide — same shape as merged Series' above.
    private val bulkSelectedMergedVodKeys = mutableSetOf<String>()
    private var bulkSelectMergedVodMode = false
    private val bulkSelectMergedVodIdleRunnable = Runnable {
        if (bulkSelectMergedVodMode && bulkSelectedMergedVodKeys.isNotEmpty()) {
            showBulkSelectIdlePrompt(
                count = bulkSelectedMergedVodKeys.size,
                onMoveToFavorites = {
                    val items = bulkSelectedMergedVodKeys.mapNotNull { key ->
                        val (serverIndex, streamId) = key.split(":", limit = 2)
                        viewModel.mergedVod.value.firstOrNull { it.serverIndex == serverIndex.toInt() && it.streamId == streamId.toInt() }
                    }
                    viewModel.bulkHideMergedVod(items)
                    Toast.makeText(this, "${bulkSelectedMergedVodKeys.size} movies hidden", Toast.LENGTH_SHORT).show()
                    clearBulkSelectionMergedVod()
                },
                onUnselectAll = { clearBulkSelectionMergedVod() },
                itemLabel = "movie",
                actionLabel = "Hide Selected"
            )
        }
    }

    private fun clearBulkSelectionMergedVod() {
        bulkSelectedMergedVodKeys.clear()
        bulkSelectMergedVodMode = false
        bulkSelectHandler.removeCallbacks(bulkSelectMergedVodIdleRunnable)
        mergedVodAdapter.submitBulkSelection(emptySet())
        updateBulkSelectUi()
    }

    // Continue Watching bulk-select (History tab) — same shape as the others above, but clears
    // items from Continue Watching (dismiss, preserving resume position) rather than favoriting/
    // hiding. Keys are "v:$streamId" / "s:$seriesId" (see WatchingAdapter kdoc).
    private val bulkSelectedWatchingKeys = mutableSetOf<String>()
    private var bulkSelectWatchingMode = false
    private val bulkSelectWatchingIdleRunnable = Runnable {
        if (bulkSelectWatchingMode && bulkSelectedWatchingKeys.isNotEmpty()) {
            showBulkSelectIdlePrompt(
                count = bulkSelectedWatchingKeys.size,
                onMoveToFavorites = { commitBulkClearWatching() },
                onUnselectAll = { clearBulkSelectionWatching() },
                itemLabel = "item",
                actionLabel = "Clear Selected"
            )
        }
    }

    private fun commitBulkClearWatching() {
        bulkSelectedWatchingKeys.forEach { key ->
            val (type, id) = key.split(":", limit = 2)
            if (type == "v") viewModel.dismissVodFromContinueWatching(id.toInt())
            else viewModel.dismissSeriesFromContinueWatching(id.toInt())
        }
        Toast.makeText(this, "${bulkSelectedWatchingKeys.size} removed from Continue Watching", Toast.LENGTH_SHORT).show()
        clearBulkSelectionWatching()
    }

    private fun clearBulkSelectionWatching() {
        bulkSelectedWatchingKeys.clear()
        bulkSelectWatchingMode = false
        bulkSelectHandler.removeCallbacks(bulkSelectWatchingIdleRunnable)
        watchingAdapter.submitBulkSelection(emptySet())
        updateBulkSelectUi()
    }

    // Favorites tab bulk-select — same shape as the others above, but removes from favorites
    // instead of adding/hiding/clearing. Keys are CombinedFavorite.id ("primary:$streamId" or
    // "$serverIndex:$streamId") since this tab mixes primary and merged-provider favorites.
    private val bulkSelectedFavoriteIds = mutableSetOf<String>()
    private var bulkSelectFavoritesMode = false
    private val bulkSelectFavoritesIdleRunnable = Runnable {
        if (bulkSelectFavoritesMode && bulkSelectedFavoriteIds.isNotEmpty()) {
            showBulkSelectIdlePrompt(
                count = bulkSelectedFavoriteIds.size,
                onMoveToFavorites = { commitBulkRemoveFavorites() },
                onUnselectAll = { clearBulkSelectionFavorites() },
                itemLabel = "channel",
                actionLabel = "Remove Selected"
            )
        }
    }

    private fun commitBulkRemoveFavorites() {
        val primaryIds = bulkSelectedFavoriteIds
            .filter { it.startsWith("primary:") }
            .mapNotNull { it.substringAfter("primary:").toIntOrNull() }
        val groupIds = bulkSelectedFavoriteIds
            .filter { it.startsWith("group:") }
            .map { it.removePrefix("group:") }
        val mergedKeys = bulkSelectedFavoriteIds
            .filterNot { it.startsWith("primary:") || it.startsWith("group:") }
            .toSet()
        if (primaryIds.isNotEmpty()) viewModel.bulkRemoveFavorites(primaryIds)
        if (groupIds.isNotEmpty()) viewModel.clearGroupFavorites(groupIds)
        if (mergedKeys.isNotEmpty()) viewModel.bulkRemoveMergedFavorites(mergedKeys)
        Toast.makeText(this, "Removed ${bulkSelectedFavoriteIds.size} from favorites", Toast.LENGTH_SHORT).show()
        clearBulkSelectionFavorites()
    }

    private fun clearBulkSelectionFavorites() {
        bulkSelectedFavoriteIds.clear()
        bulkSelectFavoritesMode = false
        bulkSelectHandler.removeCallbacks(bulkSelectFavoritesIdleRunnable)
        combinedFavoriteAdapter.submitBulkSelection(emptySet())
        updateBulkSelectUi()
    }

    // Favorites drag-reorder — restores the manual-order feature Favorites lost when it became a
    // combined primary+merged list (see MergedChannelEntity.favOrder kdoc). Available from any
    // genre/folder chip now, not just the unfiltered "All" view — dragging within a filtered
    // subset reorders those items relative to each other, which exitFavoritesReorderMode then
    // merges back into the full favOrder sequence (see its own kdoc for how "position within a
    // filtered view" maps onto one global order).
    private lateinit var favoritesItemTouchHelper: ItemTouchHelper
    private var favoritesReorderMode = false

    private fun canReorderFavorites(): Boolean = true

    private fun enterFavoritesReorderMode() {
        favoritesReorderMode = true
        combinedFavoriteAdapter.beginReorder()
        combinedFavoriteAdapter.showDragHandles = true
        combinedFavoriteAdapter.notifyDataSetChanged()
        updateBulkSelectUi()
        // In landscape, the channel-list column auto-collapses back to just the mini player 10s
        // after picking something to play (scheduleContentAutoCollapse) — that timer keeps
        // running regardless of what's on screen, so entering reorder mode right after playing a
        // channel could have it fire mid-selection and yank the whole column away before Done was
        // tapped. Cancelled for the duration of reorder; exitFavoritesReorderMode reschedules it.
        cancelContentAutoCollapse()
    }

    // Keeps favoritesReorderMode true (and the live combinedFavorites collector blocked) until
    // the DB write actually lands, so that collector's next emission already reflects the new
    // order instead of briefly re-showing the stale pre-save order — see its own kdoc for the
    // full race this avoids. Shows the reordered list immediately via submitList in the meantime
    // so Done doesn't look like it did nothing while the (usually sub-100ms) save is in flight.
    private fun exitFavoritesReorderMode(save: Boolean) {
        val newOrder = combinedFavoriteAdapter.currentOrder()
        combinedFavoriteAdapter.showDragHandles = false
        // submitList's DiffUtil pass only compares CombinedFavorite data — it has no idea
        // showDragHandles (an adapter-level flag, not part of the item) just changed, so a row
        // whose content DiffUtil considers unchanged can be skipped for rebinding, leaving its
        // checkbox visibly stuck on. notifyDataSetChanged right after forces every visible row to
        // actually rebind against the new showDragHandles = false state.
        combinedFavoriteAdapter.submitList(newOrder) { combinedFavoriteAdapter.notifyDataSetChanged() }
        updateBulkSelectUi()
        if (save) {
            // newOrder is whatever was on screen — the full list on "All", or just a genre/
            // folder's filtered subset otherwise (see canReorderFavorites/genreFilterFavorites).
            // saveCombinedFavOrder writes favOrder = index for exactly the ids passed in, so
            // saving a filtered subset alone would silently renumber only those items down to
            // 0..N and leave every favorite outside the filter with its old, now-colliding
            // favOrder values. mergeReorderedSubsetIntoFullOrder splices newOrder's relative
            // order back into the full list in place of the filtered items' old positions,
            // leaving every other favorite's relative order untouched — so dragging within a
            // genre chip still means something coherent globally once the filter is cleared.
            val fullOrder = mergeReorderedSubsetIntoFullOrder(viewModel.combinedFavorites.value, newOrder)
            lifecycleScope.launch {
                viewModel.saveCombinedFavOrderAndAwait(fullOrder.map { it.id })
                favoritesReorderMode = false
            }
        } else {
            favoritesReorderMode = false
        }
        // Resume the normal auto-collapse behavior now that reorder mode is done — see
        // enterFavoritesReorderMode's kdoc for why it was cancelled.
        if (isLandscapeMode() && !contentColumnCollapsed) scheduleContentAutoCollapse()
    }

    private class FavoritesReorderCallback(
        private val adapter: CombinedFavoriteAdapter
    ) : ItemTouchHelper.SimpleCallback(
        ItemTouchHelper.UP or ItemTouchHelper.DOWN, 0
    ) {
        override fun onMove(
            recyclerView: RecyclerView,
            viewHolder: RecyclerView.ViewHolder,
            target: RecyclerView.ViewHolder
        ): Boolean {
            adapter.moveItem(viewHolder.bindingAdapterPosition, target.bindingAdapterPosition)
            return true
        }

        override fun isLongPressDragEnabled(): Boolean = false
        override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {}

        // Called once the drag gesture actually ends (finger lifted, item settled) — the right
        // moment to reshuffle a checked group as one block, see moveItem/finishGroupMoveIfNeeded's
        // kdoc for why that can't safely happen mid-gesture.
        override fun clearView(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder) {
            super.clearView(recyclerView, viewHolder)
            adapter.finishGroupMoveIfNeeded()
        }
    }

    private val notifPermLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    private val settingsLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { _ ->
        // Sync sort mode in case it changed in settings
        viewModel.setSortMode(
            when (viewModel.channelSort.value) {
                HomeViewModel.ChannelSort.DEFAULT -> 0
                HomeViewModel.ChannelSort.NAME_AZ -> 1
                HomeViewModel.ChannelSort.MOST_WATCHED -> 2
                HomeViewModel.ChannelSort.RECENTLY_WATCHED -> 3
                HomeViewModel.ChannelSort.MOST_RELIABLE -> 4
            }
        )
    }
    private val playerLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        playerOpenedAtMs = -com.iptvapp.ui.player.StreamSlot.OPENS_WITHIN_MS
        if (phone != null) {
            backFromFullScreen(result)
            return@registerForActivityResult
        }
        // A merged-provider channel's fullscreen exit used to always land on Favorites, same as
        // a primary channel — PlayerActivity never returned server_index/merged_stream_id at
        // all, so there was no way to tell the two apart here. Now that it does, route back to
        // wherever the channel actually lives: Providers tab (jumping straight to its
        // folder/category, same "go to where I'm watching" behavior Favorites already gets) for
        // a merged channel, Favorites for a primary one.
        val returnedServerIndex = result.data?.getIntExtra("server_index", -1) ?: -1
        val returnedMergedStreamId = result.data?.getIntExtra("merged_stream_id", -1) ?: -1
        if (result.resultCode == Activity.RESULT_OK && returnedServerIndex != -1 && returnedMergedStreamId != -1) {
            suppressMiniAutoResume = true
            // Previously only flipped currentMiniServerIndex/currentMiniMergedStreamId and
            // switched tabs — it never actually started the mini player (no setMediaItem/
            // prepare/playWhenReady call anywhere in this branch, unlike the primary-channel
            // branch below) and never scrolled/highlighted the returned channel in any adapter,
            // so exiting fullscreen for a merged channel silently stopped playback and left
            // focus wherever it happened to already be. playMergedChannel() is the same function
            // every other merged-channel play path already goes through — it resolves the
            // stream URL, starts the mini player, persists last-played, AND sets the "currently
            // playing" key on every merged/combined adapter so the right row highlights.
            lifecycleScope.launch {
                val channel = viewModel.getMergedChannelByIndexAndId(returnedServerIndex, returnedMergedStreamId)
                if (channel != null) playMergedChannel(channel)
            }
            // Selecting the tab fires onTabSelected -> showAllProviders() synchronously, which
            // reads currentMiniServerIndex/currentMiniMergedStreamId (set above by
            // playMergedChannel) and does the "jump straight to this channel's folder" itself —
            // no need to duplicate that logic here, just make sure it's treated as a fresh visit
            // to the tab. TabLayout.select() is a no-op (doesn't fire onTabSelected) if that tab
            // was already selected before opening fullscreen — call showAllProviders() directly
            // in that case.
            // The Providers tab switched off in Settings: the channel plays on where you were.
            if (!providersTabShown) return@registerForActivityResult
            providersTabVisitedSinceTabSwitch = false
            if (binding.tabLayout.selectedTabPosition == TAB_PROVIDERS) {
                showAllProviders()
            } else {
                binding.tabLayout.getTabAt(TAB_PROVIDERS)?.select()
            }
            return@registerForActivityResult
        }

        // Primary-provider channel (or nothing returned) — always return to Favorites, same as
        // before.
        binding.tabLayout.getTabAt(TAB_FAVORITES)?.select()
        showFavorites()
        if (result.resultCode == Activity.RESULT_OK) {
            val returnedId  = result.data?.getIntExtra("stream_id", -1) ?: -1
            val returnedUrl = result.data?.getStringExtra("stream_url") ?: ""
            val returnedTitle = result.data?.getStringExtra("stream_title") ?: ""
            if (returnedId != -1 && returnedUrl.isNotEmpty()) {
                suppressMiniAutoResume = true
                currentMiniStreamId = returnedId
                currentMiniServerIndex = -1
                currentMiniUrl = returnedUrl
                currentMiniTitle = returnedTitle
                val movie = result.data?.getBooleanExtra("is_vod", false) == true
                currentMiniIsVod = movie
                freshMini()
                binding.tvMiniChannelName.text = returnedTitle
                if (!movie) viewModel.setCurrentlyPlaying(returnedId)
                binding.rvChannels.post {
                    val pos = channelAdapter.currentList.indexOfFirst { it.streamId == returnedId }
                    if (pos >= 0) {
                        (binding.rvChannels.layoutManager as? LinearLayoutManager)
                            ?.scrollToPositionWithOffset(pos, 0)
                    }
                }
                binding.tvPipChannelName?.text = returnedTitle
                val item = androidx.media3.common.MediaItem.fromUri(returnedUrl)
                // A movie goes on where it was left, and stays paused if it was.
                if (movie) miniPlayer?.setMediaItem(item, result.data?.getLongExtra("position_ms", 0L) ?: 0L)
                else miniPlayer?.setMediaItem(item)
                miniPlayer?.prepare()
                miniMoviePaused = movie && result.data?.getBooleanExtra("paused", false) == true
                miniPlayer?.playWhenReady = !miniMoviePaused
            }
        }
    }

    // Prevents onResume from auto-resuming "recent" channel when we just picked one from the grid
    private var suppressMiniAutoResume = false
    // A reminder notification (or the widget) asked for a specific channel. Held until the mini
    // player exists, and it wins over the cold-boot "resume whatever was on" path.
    private var pendingJumpStreamId = -1
    private var pendingJumpServerIndex = -1
    // Stays set until that channel is actually on the player. onResume used to clear the
    // one-shot guard and then re-prepare whatever was already playing.
    private var tuneInFlight = false
    private var tuneGeneration = 0
    private var tuneJob: kotlinx.coroutines.Job? = null
    private var tabPositionBeforePlayer: Int = -1
    private var pendingScrollToCurrent = false
    // True once the Providers tab has jumped-to/been browsed since the last time a DIFFERENT
    // tab was selected — the "jump straight to the playing channel" behavior only applies once
    // per visit to this tab; every tap after that steps back one level instead of re-jumping.
    private var providersTabVisitedSinceTabSwitch = false
    // Providers tab now has three independent browse modes — Live (the original behavior),
    // Movies (merged VOD, see MergedVodEntity), and Series (merged series, see
    // MergedSeriesEntity) — picked directly via three side-by-side buttons (providersModeRow).
    // Resets to LIVE whenever a different tab is selected, matching
    // providersTabVisitedSinceTabSwitch's own "fresh visit" reset just above.
    private enum class ProvidersMode { LIVE, MOVIES, SERIES }

    private fun setProvidersModeButtonHighlight() {
        // Chosen mode in the user's accent (was a fixed blue), the others muted grey.
        val active = currentAccent; val inactive = getColor(R.color.rack_text_muted)
        binding.btnProvidersModeLive?.setTextColor(if (providersMode == ProvidersMode.LIVE) active else inactive)
        binding.btnProvidersModeMovies?.setTextColor(if (providersMode == ProvidersMode.MOVIES) active else inactive)
        binding.btnProvidersModeSeries?.setTextColor(if (providersMode == ProvidersMode.SERIES) active else inactive)
        binding.btnProvidersVodSort?.visibility = if (providersMode == ProvidersMode.MOVIES) View.VISIBLE else View.GONE
    }
    private var providersMode = ProvidersMode.LIVE
    // Populated in onCreate from the ViewModel (which survives activity recreation) when
    // this instance is being recreated for a rotation — consumed once by initMiniPlayer()
    // to resume exactly what was playing instead of initMiniPlayer()'s normal fallback of
    // loading the last-watched *live* channel, which would otherwise silently replace
    // whatever movie/show was actually in the mini player.
    private var restoredMiniState: HomeViewModel.MiniPlayerState? = null

    // Cast-to-device from the mini player (see CastRelayManager kdoc) - same scanner PlayerActivity
    // uses, sending whatever the mini player currently has open instead of a full-player stream.
    private val castScanLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val code = result.data?.getStringExtra(CastQrScanActivity.EXTRA_CODE) ?: return@registerForActivityResult
        sendMiniCastToScannedCode(code)
    }
    private val castCameraPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) launchMiniCastScanner() else {
            Toast.makeText(this, "No camera access — use \"Enter code manually\" instead", Toast.LENGTH_LONG).show()
            showManualMiniCastCodeDialog()
        }
    }

    /** Same chooser PlayerActivity's Watch Party menu offers for "Cast to a Device" - scanning
     * isn't the only path once camera permission is granted, so this stays reachable even when
     * a scan gets cancelled or the receiver's QR won't focus. */
    private fun showMiniCastMenu() {
        val currentChannel = if (currentMiniUrl.isNotBlank() && !currentMiniIsVod) {
            binding.tvMiniChannelName.text.toString().takeIf { it.isNotBlank() }
        } else null
        com.iptvapp.ui.cast.CastDevicePickerUi.show(
            activity = this,
            onSamsungLgCast = {
                val remembered = castRelay.lastSentCode
                if (remembered != null) {
                    AlertDialog.Builder(this)
                        .setTitle("Cast to a Device")
                        .setItems(arrayOf("Cast to same device", "Scan a QR code", "Enter code manually")) { _, which ->
                            when (which) {
                                0 -> sendMiniCastToScannedCode(remembered)
                                1 -> requestMiniCastCameraAndScan()
                                else -> showManualMiniCastCodeDialog()
                            }
                        }
                        .show()
                } else {
                    AlertDialog.Builder(this)
                        .setTitle("Cast to a Device")
                        .setItems(arrayOf("Scan a QR code", "Enter code manually")) { _, which ->
                            if (which == 0) requestMiniCastCameraAndScan() else showManualMiniCastCodeDialog()
                        }
                        .show()
                }
            },
            onPlayToDevice = if (currentChannel != null) { peer ->
                // A main-provider channel played from the Providers browser keeps its id in currentMiniMergedStreamId.
                val sid = when {
                    currentMiniServerIndex != -1 -> currentMiniMergedStreamId
                    currentMiniStreamId > 0 -> currentMiniStreamId
                    else -> currentMiniMergedStreamId
                }
                flingLiveChannelToTv(currentChannel, currentMiniServerIndex, sid, peer)
            } else null
        )
    }

    private fun legacyShowMiniCastMenu() {
        val remembered = castRelay.lastSentCode
        if (remembered != null) {
            AlertDialog.Builder(this)
                .setTitle("Cast to a Device")
                .setItems(arrayOf("Cast to same device", "Scan a QR code", "Enter code manually")) { _, which ->
                    when (which) {
                        0 -> sendMiniCastToScannedCode(remembered)
                        1 -> requestMiniCastCameraAndScan()
                        else -> showManualMiniCastCodeDialog()
                    }
                }
                .show()
        } else {
            AlertDialog.Builder(this)
                .setTitle("Cast to a Device")
                .setItems(arrayOf("Scan a QR code", "Enter code manually")) { _, which ->
                    if (which == 0) requestMiniCastCameraAndScan() else showManualMiniCastCodeDialog()
                }
                .show()
        }
    }

    private fun requestMiniCastCameraAndScan() {
        val granted = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        if (granted) launchMiniCastScanner() else castCameraPermissionLauncher.launch(Manifest.permission.CAMERA)
    }

    private fun launchMiniCastScanner() {
        castScanLauncher.launch(Intent(this, CastQrScanActivity::class.java))
    }

    private fun showManualMiniCastCodeDialog() {
        val input = EditText(this).apply {
            hint = "e.g. k3m9x7qp"
            setSingleLine(true)
            inputType = android.text.InputType.TYPE_CLASS_TEXT or
                android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        }
        val pad = (16 * resources.displayMetrics.density).toInt()
        val wrap = android.widget.FrameLayout(this).apply {
            setPadding(pad * 2, pad, pad * 2, 0)
            addView(input)
        }
        AlertDialog.Builder(this)
            .setTitle("Enter cast code")
            .setMessage("Type the code shown on the other device.")
            .setView(wrap)
            .setPositiveButton("Cast") { _, _ ->
                val typed = input.text.toString()
                val normalized = CastBox.normalizePhrase(typed)
                if (!CastBox.looksLikeCode(normalized)) {
                    Toast.makeText(this, "Enter the whole code shown on the other device", Toast.LENGTH_LONG).show()
                    return@setPositiveButton
                }
                sendMiniCastToScannedCode(CastBox.manualPayload(typed))
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** Which provider the last [resolveMiniCastUrl] decided to cast through, so the channel
     *  pack is built from that same provider. A pack from the account this phone is using
     *  would knock the mini player off as soon as the TV changed channel. */
    private var lastMiniCastServerIndex: Int = -1

    /** Same ceiling as PlayerActivity. A 2015 TV decrypts the pack in interpreted JS, and
     *  200 channels is about half a second, paid once when the cast arrives. */
    private val MINI_CAST_PACK_LIMIT = 200

    /** Same account-limits/failover dance as PlayerActivity.resolveCastUrl. */
    private suspend fun resolveMiniCastUrl(): Pair<String, String?> {
        val idx = currentMiniServerIndex
        lastMiniCastServerIndex = idx
        val limits = try { repository.accountLimits(idx, forceRefresh = true) } catch (_: Exception) { null }
        val needsOtherProvider = limits == null || limits.isSingleConnection || limits.atLimit
        if (!needsOtherProvider) return currentMiniUrl to null

        if (currentMiniIsVod) {
            return currentMiniUrl to "Cast sent — this account allows one stream at a time, so playback here will stop"
        }
        val match = try {
            repository.findFailoverChannel(currentMiniTitle, idx)
        } catch (_: Exception) { null }
            ?: return currentMiniUrl to "Cast sent — no other provider has this channel, so playback here will stop"

        val (matchServerIndex, matchStreamId, _) = match
        return try {
            val url = if (matchServerIndex == -1) repository.getLiveStreamUrl(matchStreamId)
                      else repository.getMergedLiveStreamUrl(matchServerIndex, matchStreamId)
            lastMiniCastServerIndex = matchServerIndex
            url to null
        } catch (_: Exception) {
            currentMiniUrl to "Cast sent — couldn't use your other provider, so playback here may stop"
        }
    }

    private data class MiniPackSource(val streamId: Int, val name: String)

    /** Channels around whatever the mini player has on, so the receiver can flip.
     *  The category of the playing channel comes first, then favourites, then the rest of
     *  the primary provider. A merged-provider cast is not padded with the primary account. */
    private suspend fun miniPackSource(): List<MiniPackSource> {
        val watching = currentMiniServerIndex
        val hereId = if (watching != -1) currentMiniMergedStreamId else currentMiniStreamId
        val usIds = try {
            repository.getLiveCategories().first()
                .filter { com.iptvapp.util.CategoryFilters.isUsCategory(it.categoryName) }
                .map { it.categoryId }
                .toSet()
        } catch (_: Exception) { emptySet() }
        val raw: List<MiniPackSource> = try {
            if (watching != -1) {
                val current = repository.getMergedChannelByIndexAndId(watching, hereId)
                if (current != null && com.iptvapp.util.CategoryFilters.isUsCategory(current.categoryName)) {
                    repository.getMergedChannelsByCategory(watching, current.categoryId).first()
                        .filter { com.iptvapp.util.CategoryFilters.isUsCategory(it.categoryName) }
                        .map { MiniPackSource(it.streamId, it.name) }
                } else emptyList()
            } else {
                val current = if (hereId > 0) repository.getChannelById(hereId) else null
                val list = if (!current?.categoryId.isNullOrBlank() && current!!.categoryId in usIds) {
                    repository.getChannelsByCategory(current.categoryId!!).first()
                } else {
                    repository.getAllChannels().first().filter { it.categoryId != null && it.categoryId in usIds }
                }
                list.filter { it.categoryId != null && it.categoryId in usIds }
                    .map { MiniPackSource(it.streamId, it.name) }
            }
        } catch (_: Exception) {
            emptyList()
        }

        fun window(list: List<MiniPackSource>): List<MiniPackSource> {
            if (list.size <= MINI_CAST_PACK_LIMIT) return list
            val around = list.indexOfFirst { it.streamId == hereId }.let { if (it < 0) 0 else it }
            val start = (around - MINI_CAST_PACK_LIMIT / 2).coerceIn(0, list.size - MINI_CAST_PACK_LIMIT)
            return list.subList(start, start + MINI_CAST_PACK_LIMIT)
        }

        val seed = if (raw.isNotEmpty()) window(raw) else emptyList()
        if (watching != -1) return seed

        val out = seed.toMutableList()
        val seen = out.mapTo(mutableSetOf()) { it.streamId }
        try {
            for (f in db.channelDao().getFavoriteChannelsBlocking()) {
                if (f.categoryId == null || f.categoryId !in usIds) continue
                if (out.size >= MINI_CAST_PACK_LIMIT) break
                if (seen.add(f.streamId)) out += MiniPackSource(f.streamId, f.name)
            }
        } catch (_: Exception) { }
        if (out.size < MINI_CAST_PACK_LIMIT) {
            try {
                for (c in repository.getAllChannels().first()) {
                    if (c.categoryId == null || c.categoryId !in usIds) continue
                    if (out.size >= MINI_CAST_PACK_LIMIT) break
                    if (seen.add(c.streamId)) out += MiniPackSource(c.streamId, c.name)
                }
            } catch (_: Exception) { }
        }
        return out
    }

    private suspend fun miniCastEpg(
        serverIdx: Int,
        streamIds: List<Int>
    ): Map<Int, List<CastRelayManager.CastProgramme>> {
        if (streamIds.isEmpty()) return emptyMap()
        return try {
            val now = System.currentTimeMillis()
            fun ms(v: Long) = if (v < 100_000_000_000L) v * 1000L else v
            db.epgDao().getEpgForStreams(streamIds, serverIdx).first()
                .filter { ms(it.stopTimestamp) > now }
                .groupBy { it.streamId }
                .mapValues { (_, rows) ->
                    rows.sortedBy { ms(it.startTimestamp) }
                        .take(3)
                        .map {
                            CastRelayManager.CastProgramme(it.title, ms(it.startTimestamp), ms(it.stopTimestamp))
                        }
                }
        } catch (_: Exception) {
            emptyMap()
        }
    }

    private suspend fun buildMiniCastPack(viaServerIndex: Int): List<CastRelayManager.CastChannel> {
        return try {
            val favs = miniPackSource()
            if (favs.isEmpty()) return emptyList()
            if (viaServerIndex == currentMiniServerIndex) {
                val urls = repository.buildLiveStreamUrls(viaServerIndex, favs.map { it.streamId })
                val guide = miniCastEpg(viaServerIndex, favs.map { it.streamId })
                favs.mapNotNull { ch ->
                    urls[ch.streamId]?.let {
                        CastRelayManager.CastChannel(ch.name, it, guide[ch.streamId].orEmpty())
                    }
                }
            } else {
                val matches = repository.findFailoverChannels(favs.map { it.name }, currentMiniServerIndex)
                val hits = favs.mapNotNull { ch ->
                    matches[com.iptvapp.util.ChannelNameMatcher.normalize(ch.name)]
                }
                val urlsByServer = hits.groupBy { it.first }
                    .mapValues { (idx, list) -> repository.buildLiveStreamUrls(idx, list.map { it.second }) }
                val guideByServer = hits.groupBy { it.first }
                    .mapValues { (idx, list) -> miniCastEpg(idx, list.map { it.second }) }
                hits.mapNotNull { (idx, sid, name) ->
                    urlsByServer[idx]?.get(sid)?.let {
                        CastRelayManager.CastChannel(name, it, guideByServer[idx]?.get(sid).orEmpty())
                    }
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun sendMiniCastToScannedCode(code: String) {
        if (currentMiniUrl.isBlank()) {
            Toast.makeText(this, "Nothing playing to cast", Toast.LENGTH_SHORT).show()
            return
        }
        Toast.makeText(this, "Casting...", Toast.LENGTH_SHORT).show()
        lifecycleScope.launch {
            val (castUrl, warning) = resolveMiniCastUrl()
            val pack = if (currentMiniIsVod) emptyList() else buildMiniCastPack(lastMiniCastServerIndex)
            when (castRelay.send(code, castUrl, currentMiniTitle, pack)) {
                is CastSendResult.Sent -> {
                    castRelay.lastSentCode = code
                    val msg = warning
                        ?: if (pack.isEmpty() && !currentMiniIsVod)
                            "Cast sent — but no channel list went with it, so they can't change channel"
                        else "Cast sent — ${pack.size} channels they can flip through"
                    Toast.makeText(
                        this@HomeActivity,
                        msg,
                        if (warning != null || pack.isEmpty()) Toast.LENGTH_LONG else Toast.LENGTH_SHORT
                    ).show()
                }
                is CastSendResult.InvalidCode -> {
                    if (castRelay.lastSentCode == code) castRelay.lastSentCode = null
                    Toast.makeText(this@HomeActivity, "That code doesn't match a waiting device", Toast.LENGTH_LONG).show()
                }
                is CastSendResult.ReceiverTooOld -> {
                    if (castRelay.lastSentCode == code) castRelay.lastSentCode = null
                    Toast.makeText(this@HomeActivity, "Update the app on that device before casting to it", Toast.LENGTH_LONG).show()
                }
                is CastSendResult.SendFailed ->
                    Toast.makeText(this@HomeActivity, "Couldn't send the cast — try again", Toast.LENGTH_LONG).show()
            }
        }
    }

    // ── Voice tune (v7.14): the mic in the search box (util/VoiceTuner) ──

    private val voiceLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val heard = result.data?.getStringArrayListExtra(android.speech.RecognizerIntent.EXTRA_RESULTS)
        if (result.resultCode != Activity.RESULT_OK || heard.isNullOrEmpty()) return@registerForActivityResult
        lifecycleScope.launch {
            val target = viewModel.resolveVoice(heard)
            if (target == null) {
                Toast.makeText(this@HomeActivity, "Couldn't find a channel or show for \"${heard.first()}\"", Toast.LENGTH_LONG).show()
                return@launch
            }
            playTuneTarget(target)
        }
    }

    private suspend fun playTuneTarget(target: com.iptvapp.util.VoiceTuner.Target) {
        Toast.makeText(
            this@HomeActivity,
            target.showTitle?.let { "$it — on ${target.channelName}" } ?: "Tuning ${target.channelName}",
            Toast.LENGTH_SHORT
        ).show()
        if (phone != null) {
            if (target.serverIndex == -1) watchFull(viewModel.getChannelById(target.streamId), null)
            else watchFull(null, viewModel.getMergedChannelByIndexAndId(target.serverIndex, target.streamId))
            return
        }
        if (target.serverIndex == -1) {
            val ch = viewModel.getChannelById(target.streamId) ?: return
            playInMiniPlayer(ch)
            viewModel.markChannelWatched(ch.streamId)
            viewModel.setCurrentlyPlaying(ch.streamId)
        } else {
            viewModel.getMergedChannelByIndexAndId(target.serverIndex, target.streamId)?.let { playMergedChannel(it) }
        }
    }

    // ── A paired phone (car box with "Let my phone pair with this device" on) ──

    /** A channel picked on the paired phone: plays here in the mini player, like a voice tune. */
    override suspend fun remoteTune(name: String, exact: com.iptvapp.util.VoiceTuner.Target?): Boolean {
        val target = exact ?: viewModel.resolveVoice(listOf(name))
        if (target == null) {
            Toast.makeText(this, "Couldn't find \"$name\" here", Toast.LENGTH_LONG).show()
            return true
        }
        playTuneTarget(target)
        return true
    }

    private fun startVoiceTune() {
        val intent = Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL, android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(android.speech.RecognizerIntent.EXTRA_PROMPT, "Say a channel or a show")
            putExtra(android.speech.RecognizerIntent.EXTRA_MAX_RESULTS, 5)
        }
        try {
            voiceLauncher.launch(intent)
        } catch (_: android.content.ActivityNotFoundException) {
            Toast.makeText(this, "Voice input isn't available on this device", Toast.LENGTH_LONG).show()
        }
    }

    private val timelineLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        endGuideOver()
        if (result.resultCode == Activity.RESULT_OK) {
            val data = result.data ?: return@registerForActivityResult
            val streamId = data.getIntExtra("stream_id", -1)
            val serverIndex = data.getIntExtra("server_index", -1)
            val mergedStreamId = data.getIntExtra("merged_stream_id", -1)
            // Merged/secondary-provider rows send stream_id=-1 alongside a real
            // server_index/merged_stream_id pair (see EpgTimelineActivity.playChannel) — only
            // bail if NEITHER identity is present at all.
            if (streamId == -1 && (serverIndex == -1 || mergedStreamId == -1)) return@registerForActivityResult
            // Set synchronously — onResume fires after this callback and reads this flag
            suppressMiniAutoResume = true
            if (streamId == -1) {
                lifecycleScope.launch {
                    val channel = viewModel.getMergedChannelByIndexAndId(serverIndex, mergedStreamId) ?: return@launch
                    val replayUrl = data.getStringExtra("timeshift_url")
                    val replayTitle = data.getStringExtra("timeshift_title")
                    if (replayUrl != null && replayTitle != null) {
                        // A replay on another provider: full screen in catch-up mode, like the main one.
                        openPlayer(
                            replayUrl, replayTitle, -1,
                            serverIndex = serverIndex, mergedStreamId = mergedStreamId,
                            catchupStartSec = data.getLongExtra("catchup_start_sec", 0L),
                            catchupDurationMin = data.getIntExtra("catchup_duration_min", 0),
                            catchupChannelName = channel.name
                        )
                    } else if (data.getBooleanExtra("full_screen", false)) {
                        // Sports Now's Full screen: it already previewed the game in its own player.
                        openPlayer(viewModel.getMergedLiveStreamUrl(serverIndex, mergedStreamId), channel.name, -1,
                            serverIndex = serverIndex, mergedStreamId = mergedStreamId)
                    } else if (phone != null) {
                        watchFull(null, channel)
                    } else {
                        playMergedChannel(channel)
                    }
                }
                return@registerForActivityResult
            }
            val timeshiftUrl = data.getStringExtra("timeshift_url")
            val timeshiftTitle = data.getStringExtra("timeshift_title")
            lifecycleScope.launch {
                val channel = viewModel.getChannelById(streamId) ?: return@launch
                if (timeshiftUrl != null && timeshiftTitle != null) {
                    // Replays open full screen in catch-up mode (seek bar, pause, skip) — the mini
                    // player can only play them like a live channel.
                    openPlayer(
                        timeshiftUrl, timeshiftTitle, streamId,
                        catchupStartSec = data.getLongExtra("catchup_start_sec", 0L),
                        catchupDurationMin = data.getIntExtra("catchup_duration_min", 0),
                        catchupChannelName = channel.name
                    )
                } else {
                    if (data.getBooleanExtra("full_screen", false)) openPlayer(viewModel.getLiveStreamUrl(streamId), channel.name, streamId)
                    else if (phone != null) watchFull(channel, null)
                    else playInMiniPlayer(channel)
                    // Recently watched / view counts and cold-boot resume, as TvHomeActivity's
                    // guideLauncher does for the same picks (guide grid and search).
                    viewModel.markChannelWatched(channel.streamId)
                    viewModel.setCurrentlyPlaying(channel.streamId)
                }
            }
        }
    }
    private val viewModel: HomeViewModel by viewModels()
    @Inject lateinit var okHttpClient: okhttp3.OkHttpClient
    @Inject lateinit var playbackHandoffManager: com.iptvapp.sync.PlaybackHandoffManager
    @Inject lateinit var repository: XtreamRepository
    @Inject lateinit var movieChannels: com.iptvapp.data.moviechannels.MovieChannels
    @Inject lateinit var profileSwitcher: com.iptvapp.data.profile.ProfileSwitcher
    @Inject lateinit var smartChannels: com.iptvapp.data.smart.SmartChannelStore
    @Inject lateinit var castRelay: CastRelayManager
    private lateinit var categoryAdapter: CategoryAdapter
    private lateinit var channelAdapter: ChannelAdapter
    private lateinit var mergedChannelAdapter: MergedChannelAdapter
    private lateinit var mergedVodAdapter: MergedVodAdapter
    private lateinit var mergedSeriesAdapter: MergedSeriesAdapter
    private lateinit var combinedFavoriteAdapter: CombinedFavoriteAdapter
    // Favorites' "What's On Now" strip (see HomeViewModel.loadWhatsOnNow's kdoc) — built here
    // rather than lazily since it needs to exist before setupAdapters' RecyclerView wiring runs.
    private val whatsOnNowAdapter: WhatsOnNowAdapter by lazy {
        WhatsOnNowAdapter(onClick = { entry ->
            // Was just playInMiniPlayer alone — that's what actually starts playback, but the
            // Favorites list row highlight (CombinedFavoriteAdapter.currentlyPlayingId) and its
            // "scroll to what's playing" behavior are both driven by explicit calls at each row's
            // own click handler (see Favorites' own onChannelClick above), not automatically
            // inside playInMiniPlayer — so tapping a card played the channel but the Favorites
            // list below never scrolled to it or lit it up as the CombinedFavorite.Primary id
            // format ("primary:$streamId" — see CombinedFavorite.Primary.id) it actually is.
            val combinedId = "primary:${entry.channel.streamId}"
            currentMiniCombinedFavoriteId = combinedId
            combinedFavoriteAdapter.setCurrentlyPlayingId(combinedId)
            // The strip itself never showed which of its own cards was playing, only the
            // separate Favorites list below — highlight it here too so tapping a card in the
            // strip is visually confirmed right where you tapped, not just further down the
            // screen. See WhatsOnNowAdapter.setCurrentlyPlayingStreamId's kdoc.
            whatsOnNowAdapter.setCurrentlyPlayingStreamId(entry.channel.streamId)
            playInMiniPlayer(entry.channel)
            scrollFavoritesToCombinedId(combinedId)
            scrollWhatsOnNowToStreamId(entry.channel.streamId)
        })
    }
    // Live tab now merges the primary provider with every configured secondary provider, same
    // shape as the Favorites tab's combinedFavoriteAdapter. categoryAdapter/channelAdapter stay
    // in use elsewhere (Categories/Movies reuse categoryAdapter; channelAdapter still backs the
    // Providers tab's per-server drill-down), just no longer for the Live tab itself.
    private lateinit var liveCategoryAdapter: LiveCategoryAdapter
    private lateinit var liveChannelAdapter: LiveChannelAdapter
    private lateinit var vodAdapter: VodAdapter
    private lateinit var seriesAdapter: SeriesAdapter
    private lateinit var watchingAdapter: WatchingAdapter
    private lateinit var guideAdapter: GuideAdapter

    private var miniPlayer: ExoPlayer? = null
    private var currentMiniStreamId: Int = -1
    // -1 = primary server. Set alongside currentMiniStreamId whenever a merged channel loads
    // into the mini player, so the eventual "go fullscreen" openPlayer() call can pass the right
    // server_index/merged_stream_id extras through to PlayerActivity for live EPG refresh.
    private var currentMiniServerIndex: Int = -1
    // The merged channel's real per-server stream id — currentMiniStreamId itself stays -1 for
    // merged channels (see playMergedChannel), so this carries the id PlayerActivity actually
    // needs for get_short_epg calls.
    private var currentMiniMergedStreamId: Int = -1
    // Merged (Providers) channels always play with currentMiniStreamId == -1 (no DB-backed
    // identity), so that alone can't drive the combined Favorites list's "now playing"
    // highlight — this tracks the actual CombinedFavorite.id ("primary:<id>" or
    // "<serverIndex>:<id>") of whichever item in that list was last clicked, primary or merged.
    private var currentMiniCombinedFavoriteId: String? = null
    private var currentMiniUrl: String = ""
    private var currentMiniTitle: String = ""
    // Explicitly tracked instead of regexing currentMiniUrl for "movie|vod" — that regex
    // missed series episode URLs (which contain "series", not "movie"/"vod"), causing the
    // fullscreen button to treat series as live and skip resume-position entirely.
    private var currentMiniIsVod: Boolean = false
    private var miniRetryCount: Int = 0
    /** Tells new trouble from the same trouble going on, so its five attempts do run out, and only then. */
    private val miniSteady = com.iptvapp.ui.player.SteadyPlay()

    /** Something else is opened, or the person asked again: all its attempts again. */
    private fun freshMini() {
        miniRetryCount = 0
        miniSteady.reset()
    }
    /** The same outage wait as the full player: nothing scored, resumed once (see OfflineWaiter). */
    private val miniWaiter by lazy {
        com.iptvapp.ui.player.OfflineWaiter(
            scope = { lifecycleScope },
            connectivity = { com.iptvapp.util.ConnectionGate.current(this) },
            show = { still ->
                if (!still && !miniWaitTold) {
                    miniWaitTold = true
                    Toast.makeText(this, com.iptvapp.util.OfflineWait.MINI_WAITING, Toast.LENGTH_LONG).show()
                }
            },
            hide = { miniWaitTold = false },
            probe = { replayMiniAfterOutage() },
            resume = { freshMini(); replayMiniAfterOutage() },
        )
    }
    private var miniWaitTold = false
    private val miniConnectionListener: (com.iptvapp.util.Connectivity) -> Unit = {
        runOnUiThread { miniWaiter.connectionChanged(com.iptvapp.util.ConnectionGate.current(this)) }
    }

    private fun replayMiniAfterOutage() {
        val p = miniPlayer ?: return
        if (phone != null && !miniWanted) return
        if (currentMiniUrl.isEmpty() || miniListening || !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return
        if (currentMiniIsVod && p.mediaItemCount > 0) {
            // A video carries on where it was.
            p.prepare()
            p.play()
        } else {
            p.setMediaItem(androidx.media3.common.MediaItem.fromUri(currentMiniUrl))
            p.prepare()
            p.playWhenReady = true
        }
    }
    // (tuned, requested) when the mini player substituted a more reliable copy, so full screen can
    // zap from where the requested channel sits in the list (see openPlayer).
    private var miniSubstitution: Pair<Int, Int>? = null
    // URL the "account in use" toast was last shown for — once per channel, not once per retry.
    private var miniAccountInUseNoticeUrl = ""
    /** "Your provider is in use on Living Room TV": when another MKTV has the login (the toast when none has). */
    private val takeover by lazy {
        com.iptvapp.takeover.TakeoverPrompt(
            this, small = true,
            hold = { miniPlayJob?.cancel() },
            tryAgain = { supportMini.supportReconnect() },
            say = { Toast.makeText(this, it, Toast.LENGTH_LONG).show() },
            nobody = {
                if (currentMiniUrl.isNotEmpty() && miniAccountInUseNoticeUrl != currentMiniUrl) {
                    miniAccountInUseNoticeUrl = currentMiniUrl
                    Toast.makeText(applicationContext, com.iptvapp.util.StreamErrors.ACCOUNT_IN_USE_MESSAGE, Toast.LENGTH_LONG).show()
                }
            },
        )
    }
    // Guards against recording a reliability outcome more than once per channel selection —
    // reset by playInMiniPlayer() whenever a *new* channel is chosen.
    private var lastReliabilityOutcomeStreamId: Int = -1
    private var miniPlayJob: kotlinx.coroutines.Job? = null
    /** Family Support's Retry/Reconnect for the mini player; a field, since SupportPlayer holds it weakly. */
    private val supportMini = com.iptvapp.support.SupportPlayer.Mini(
        player = { miniPlayer },
        showing = { currentMiniUrl.isNotEmpty() && !miniListening && (phone == null || miniWanted) },
        isVod = { currentMiniIsVod },
        restart = restart@{
            val p = miniPlayer ?: return@restart false
            if (currentMiniUrl.isEmpty() || miniListening) return@restart false
            miniPlayJob?.cancel()
            miniWaiter.end()
            freshMini()
            // A finished video stays finished: nothing to restart, so say the player couldn't.
            if (currentMiniIsVod && p.playbackState == Player.STATE_ENDED) return@restart false
            if (currentMiniIsVod && p.mediaItemCount > 0) {
                // A video carries on where it was.
                if (p.playbackState == Player.STATE_IDLE) p.prepare()
                p.play()
            } else {
                // A live channel rejoins at the live edge.
                p.setMediaItem(androidx.media3.common.MediaItem.fromUri(currentMiniUrl))
                p.prepare()
                p.playWhenReady = true
            }
            true
        },
    )
    private var epgRefreshJob: kotlinx.coroutines.Job? = null
    // Favorites' EPG data (both the What's On Now strip and each row's own "NOW: X • NEXT: Y"
    // text) only ever loaded once, on entering/reselecting the tab — a card or row kept showing
    // its stale program (and, for the strip, a progress bar computed against that stale
    // program's own start/stop window, so it didn't line up with real time remaining either)
    // until you left and came back to the tab, even long after the real show had ended. This
    // re-runs refreshFavoritesEpg every 60s while Favorites stays the active tab, self-
    // terminating via the same while(true)+break-on-condition-change shape as
    // startEpgRefreshLoop above.
    private var whatsOnNowRefreshJob: kotlinx.coroutines.Job? = null
    private var isPipMode = false
    private var externalPlayerChoice = "internal"
    private var currentAccent: Int = android.graphics.Color.parseColor("#008CFF")
    // Second color when the accent is a gradient preset (Sunset, Ocean …), null for a solid one.
    private var currentAccentEnd: Int? = null

    @javax.inject.Inject lateinit var prefs: PreferencesManager
    @javax.inject.Inject lateinit var db: com.iptvapp.data.local.IptvDatabase

    private var activeGenre: String? = null
    // Favorites' own genre filter — kept separate from Live's activeGenre so switching tabs
    // doesn't cross-contaminate the two (same sticky-filter bug already fixed once for Live).
    private var activeFavoriteGenre: String? = null
    private val GENRE_KEYWORDS = GenreClassifier.GENRE_KEYWORDS

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Car box pairing listens while this screen exists, MKTV is on show and the switch is on.
        com.iptvapp.remote.CarBoxPairing.homeOpened(this)
        viewModel.savedMiniPlayerState?.let { state ->
            viewModel.savedMiniPlayerState = null
            restoredMiniState = state
            currentMiniUrl = state.url
            currentMiniTitle = state.title
            currentMiniStreamId = state.streamId
            currentMiniIsVod = state.isVod
            currentMiniServerIndex = state.serverIndex
            currentMiniMergedStreamId = state.mergedStreamId
            miniWanted = state.wanted
            suppressMiniAutoResume = true
        }
        WindowCompat.setDecorFitsSystemWindows(window, false)
        UpdateChecker(this).check(lifecycleScope)
        binding = ActivityHomeBinding.inflate(layoutInflater)
        setContentView(binding.root)
        // Whenever the mini player switches to something new (from any of its many play paths):
        // the status strip's "Now playing" follows its channel label (see updateHomeStatusStrip),
        // and the readout's "Left" cell hides until refreshMiniEpg — which only runs for a live
        // channel with a guide — fills it again, so a movie never shows a stale show's time left.
        binding.tvMiniChannelName?.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) {
                binding.tvHomeStatusNow?.text = s?.toString()?.takeIf { it.isNotBlank() } ?: "—"
                binding.miniTimeLeftCell?.visibility = View.GONE
                // REC / Listen / Later are for a main-provider live channel; refreshMiniExtras brings them back.
                binding.btnMiniRec?.visibility = View.GONE
                miniRecWatchJob?.cancel()
                setMiniRecBlinking(false)
                binding.btnMiniListen?.visibility = View.GONE
                binding.miniLaterRow?.visibility = View.GONE
            }
        })
        WindowInsetsControllerCompat(window, binding.root).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        // Hiding system bars above doesn't move a front-camera punch-hole/notch cutout — that's
        // WindowInsets.Type.displayCutout, a separate inset present regardless of immersive
        // mode. On this device the cutout is a narrow TOP-CENTER punch-hole (~x 462-545 of a
        // 1008-wide screen), and topBar runs edge-to-edge starting at y=0 — its controls
        // (Providers-tab toggle, search box) land in that same horizontal band. Rather than
        // growing the whole 56dp bar taller (which left dead space across the rest of the row),
        // reserve exactly the cutout's own width as a spacer inserted before the search box —
        // everything after it (search, and anything the tab visibility logic shows further
        // right) shifts right, clear of the camera, with zero vertical/height change anywhere.
        ViewCompat.setOnApplyWindowInsetsListener(binding.topBar) { _, insets ->
            val cutoutRect = insets.displayCutout?.boundingRects?.firstOrNull()
            binding.cutoutSpacer?.updateLayoutParams<ViewGroup.LayoutParams> {
                width = cutoutRect?.width() ?: 0
            }
            insets
        }
        if (isLargeScreenDevice()) {
            binding.root.enableTvFocusHighlight()
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        setupRecyclerViews()
        if (cinePhone) phone = CinePhoneHome(this, binding, viewModel, phoneHost)
        // Settings → Channel Numbers: the numbers on the channel rows follow the chosen numbering.
        lifecycleScope.launch {
            prefs.lcnMode.collect { mode ->
                channelAdapter.lcnMode = mode
                liveChannelAdapter.lcnMode = mode
                combinedFavoriteAdapter.lcnMode = mode
            }
        }
        // Viewing profiles: the active one's avatar in the top bar opens "Who's watching?"; a Kids
        // profile has no Settings button (that button only opens Settings).
        binding.btnPhoneProfile.setOnClickListener { com.iptvapp.ui.profile.ProfileUi.showSwitcher(this, prefs, profileSwitcher) }
        lifecycleScope.launch {
            com.iptvapp.data.profile.ProfileStore.active(prefs).collect { com.iptvapp.ui.profile.ProfileUi.bindAvatar(binding.btnPhoneProfile, it) }
        }
        // Only a household with a second profile (added in Settings) sees the avatar.
        lifecycleScope.launch {
            com.iptvapp.data.profile.ProfileStore.profiles(prefs).collect {
                binding.btnPhoneProfile.visibility =
                    if (com.iptvapp.data.profile.ProfileStore.showsWhoIsWatching(it.size)) View.VISIBLE else View.GONE
            }
        }
        lifecycleScope.launch {
            prefs.kidsSafeMode.collect { kids -> binding.btnMenu.visibility = if (kids) View.GONE else View.VISIBLE }
        }
        com.iptvapp.ui.profile.ProfileUi.askAtStartIfWanted(this, prefs, profileSwitcher)
        setupTabs()
        setupSearch()
        setupMenu()
        observeViewModel()
        viewModel.loadAll()
        // The "All Providers" merged channel cache previously only ever refreshed when the
        // user manually tapped Refresh — meaning a freshly-installed app (or one that hasn't
        // opened that tab yet) showed nothing at all until a manual action. Auto-refresh it
        // once per cold start when at least one extra provider is actually configured, so
        // it's already populated by the time the user checks that tab. Gated on staleness
        // (>6h since the last successful refresh, manual or automatic) — without this, every
        // single app launch re-hit every configured provider's API regardless of how recently
        // it last succeeded, which is wasted traffic and actively counterproductive for
        // providers with strict connection limits.
        lifecycleScope.launch {
            val staleMs = 6 * 60 * 60 * 1000L
            val sinceLastRefresh = System.currentTimeMillis() - prefs.lastMergedChannelsRefresh.first()
            // isNotEmpty() checked whether any extra provider row exists at all, not whether any
            // is actually enabled — a disabled-but-not-removed provider still counts as "extra
            // providers configured" and kept firing this on every cold start with nothing to
            // actually merge, needlessly running the primary provider's own catalog through
            // refreshMergedChannels()/clearForServer() for no reason (see that function's own
            // reported-crash kdoc — this was the reliable, every-launch trigger for it on an
            // account with a disabled secondary and no other providers).
            val hasEnabledExtraServer = prefs.getExtraServersWithNick().any { it.getOrElse(5) { "true" }.toBoolean() }
            // Or the lists were downloaded under a different USA Only setting (e.g. before v7.17).
            if (hasEnabledExtraServer && (sinceLastRefresh >= staleMs || viewModel.mergedListsUsaOnlyChanged() || viewModel.mergedChannelsMissing())) {
                viewModel.refreshMergedChannels()
            }
            // Their movies and series too, which Movie Channels and My Channels play from: only
            // when missing or a day old, and after start-up has settled.
            if (hasEnabledExtraServer) movieChannels.refreshExtrasIfNeeded(delayMs = 20_000)
        }
        // Cross-device live-TV handoff (see PlaybackHandoffManager kdoc) — only on a genuine cold
        // launch (savedInstanceState == null), never on an orientation-triggered recreate, or
        // rotating the phone while sitting on Home would re-show a prompt the user may have just
        // dismissed a second ago for no reason.
        if (savedInstanceState == null) checkPlaybackHandoff()
        observeTabVisibility()
        // HomeActivity has no configChanges for orientation (unlike PlayerActivity), so
        // rotating the phone fully destroys and recreates it — this used to always force
        // Favorites regardless of what was showing before, which is why rotating while
        // watching a merged-provider channel (or right after exiting fullscreen for one)
        // kicked back to Favorites instead of staying on Providers. viewModel.lastTabPosition
        // survives rotation (it's a plain ViewModel field, not Activity state) — a true fresh
        // cold launch has it at its default of 0 (Favorites), so restoring to it is safe for
        // both cases and only changes behavior for the rotation-recreation one. Call
        // showFavorites()/select() explicitly rather than relying on TabLayout's own saved
        // instance state (which onTabSelected may not fire for), since that would leave
        // _channels showing stale data from the previous session otherwise.
        if (restoredMiniState == null) {
            // A true cold boot (process was killed, not just rotated) — viewModel is fresh, so
            // lastTabPosition is useless here. Opens on HOME (v7.33): the last-played channel
            // resumes in the mini player (LAST_PLAYED_* survives process death; a merged one
            // needs its server+id noted here), with the Smart Home rows in the list.
            lifecycleScope.launch {
                val lastServerIndex = prefs.lastPlayedServerIndex.first()
                val lastStreamId = prefs.lastPlayedStreamId.first()
                if (lastServerIndex != -1 && lastStreamId != -1) {
                    currentMiniServerIndex = lastServerIndex
                    currentMiniMergedStreamId = lastStreamId
                }
                // Where Customize Home says to open (Home unless changed there), on an ordinary launch
                // only: a link or a notification that opened MKTV keeps its own place.
                // An Easy Mode button (EasyMode) names the tab it opens.
                val easyTab = intent?.getIntExtra(com.iptvapp.data.easy.EasyMode.EXTRA_PHONE_TAB, -1) ?: -1
                val wantedTab = if (easyTab in TAB_HOME..TAB_HISTORY) easyTab else if (intent?.action != Intent.ACTION_MAIN) TAB_HOME else try {
                    when (smartHome.layout(tv = false).start) {
                        com.iptvapp.data.home.HomeLayout.StartScreen.FAVORITES -> TAB_FAVORITES
                        com.iptvapp.data.home.HomeLayout.StartScreen.LIVE -> TAB_LIVE
                        // TV only; the phone's picker doesn't offer it.
                        com.iptvapp.data.home.HomeLayout.StartScreen.FULLSCREEN_LIVE -> TAB_LIVE
                        com.iptvapp.data.home.HomeLayout.StartScreen.MOVIES -> TAB_MOVIES
                        com.iptvapp.data.home.HomeLayout.StartScreen.SERIES -> TAB_SERIES
                        com.iptvapp.data.home.HomeLayout.StartScreen.GUIDE -> TAB_GUIDE
                        com.iptvapp.data.home.HomeLayout.StartScreen.HOME -> TAB_HOME
                    }
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    TAB_HOME
                }
                // A phone in Cinematic: "Guide" opens the full guide over Home, and Live TV plays.
                val startTab = if (phone == null) wantedTab else phoneStarts(wantedTab)
                if (startTab == TAB_HOME) {
                    // HOME is tab 0, which TabLayout selects on inflation without a callback.
                    binding.tabLayout.getTabAt(TAB_HOME)?.select()
                    showHome()
                } else {
                    // Any other tab fires onTabSelected, which shows it.
                    binding.tabLayout.getTabAt(startTab)?.select()
                }
            }
        } else {
            val startTab = viewModel.lastTabPosition
            binding.tabLayout.getTabAt(startTab)?.select()
            if (startTab == TAB_HOME) showHome()
            phone?.restored()
        }
        // Landscape: land on the plain sidebar + mini player view (last-playing channel
        // loads into it via the existing initMiniPlayer()/restoredMiniState flow either
        // way) instead of immediately opening Favorites' channel list on every launch.
        collapseContentColumn()
        setupLandscapeSidebar()
        lifecycleScope.launch {
            val endHex = prefs.accentColorEnd.first()
            applyAccent(
                // A bad saved value (old build, restored backup) falls back instead of crashing.
                com.iptvapp.util.AccentColors.startOrDefault(prefs.accentColor.first()),
                com.iptvapp.util.AccentColors.parseOrNull(endHex)
            )
        }
        FeatureTourDialog.handleLaunch(this, intent, savedInstanceState)
        handleJumpToChannelExtra()

        // Landscape has no drill-down back stack of its own (categories/channels/mini-player are
        // a persistent 3-column layout, not a stack to pop) — Back fell straight through to the
        // default Activity behavior and closed the whole app on a single press. Portrait wasn't
        // affected (reported bug was landscape-specific), so this callback only engages there;
        // in portrait the system default (finish on Back) still applies untouched.
        var lastBackPressTime = 0L
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (phone?.back() == true) return
                if (!isLandscapeMode()) {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                    isEnabled = true
                    return
                }
                // Opened from Easy Mode's home: Back goes straight back there, never out of MKTV.
                if (com.iptvapp.data.easy.EasyMode.isOn(this@HomeActivity)) {
                    finish()
                    return
                }
                val now = System.currentTimeMillis()
                if (now - lastBackPressTime < 2000L) {
                    finishAffinity()
                } else {
                    lastBackPressTime = now
                    Toast.makeText(this@HomeActivity, "Press back again to exit", Toast.LENGTH_SHORT).show()
                }
            }
        })
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        // Settings → Feature Tour comes back to this Home (single top): the tour starts here.
        FeatureTourDialog.handleLaunch(this, intent, null)
        handleJumpToChannelExtra()
        // Already on screen (a reminder tapped over the app). The player exists, so tune now —
        // onStart will not run initMiniPlayer again.
        if (miniPlayer != null) consumePendingJump()
    }

    /** The phone remote's Guide: the Guide tab. */
    fun remoteGuide() {
        binding.tabLayout.getTabAt(TAB_GUIDE)?.select()
    }

    // Lets other screens (Settings' "Play This Channel", the widget, a channel reminder)
    // hand off to a specific channel without duplicating playback logic there.
    // "open_stream_id" is what reminder notifications posted before v6.96 put on the intent.
    // ReminderTune is what a tap records, because that older intent often never arrives.
    private fun handleJumpToChannelExtra() {
        val pending = ReminderTune.take(this, intent) ?: return
        pendingJumpStreamId = pending.streamId
        pendingJumpServerIndex = pending.serverIndex
        suppressMiniAutoResume = true
        tuneInFlight = true
    }

    private fun consumePendingJump() {
        val streamId = pendingJumpStreamId
        if (streamId < 0) return
        val serverIndex = pendingJumpServerIndex
        pendingJumpStreamId = -1
        pendingJumpServerIndex = -1
        val generation = ++tuneGeneration
        tuneInFlight = true
        suppressMiniAutoResume = true
        // A second tap while the first lookup is still retrying must not let the older
        // result start playback after the newer channel is already on.
        tuneJob?.cancel()
        tuneJob = lifecycleScope.launch {
            try {
                val target = viewModel.resolveReminderChannel(streamId, serverIndex)
                if (generation != tuneGeneration) return@launch
                ensureActive()
                when (target) {
                    is ReminderTarget.Primary -> {
                        playInMiniPlayer(target.channel)
                        if (!joinTune(generation)) return@launch
                        viewModel.markChannelWatched(target.channel.streamId)
                        // The mini player may have tuned a more reliable copy instead (reliableCopyOrSelf).
                        viewModel.setCurrentlyPlaying(currentMiniStreamId.takeIf { it >= 0 } ?: target.channel.streamId)
                        revealRemindedChannel(target.channel)
                    }
                    is ReminderTarget.Merged -> {
                        playMergedChannel(target.channel)
                        if (!joinTune(generation)) return@launch
                        revealRemindedMerged(target.channel)
                    }
                    null -> Toast.makeText(this@HomeActivity, "Couldn't open that channel", Toast.LENGTH_SHORT).show()
                }
            } finally {
                if (generation == tuneGeneration) {
                    tuneInFlight = false
                    suppressMiniAutoResume = false
                }
            }
        }
    }

    private suspend fun joinTune(generation: Int): Boolean {
        try {
            miniPlayJob?.join()
        } catch (e: kotlinx.coroutines.CancellationException) {
            if (generation != tuneGeneration) return false
            throw e
        } catch (_: Exception) {
            if (generation == tuneGeneration) {
                Toast.makeText(this@HomeActivity, "Couldn't open that channel", Toast.LENGTH_SHORT).show()
            }
            return false
        }
        return generation == tuneGeneration
    }

    private fun revealRemindedChannel(channel: ChannelEntity) {
        phone?.let { p ->
            pendingScrollToCurrent = true
            p.select(if (channel.isFavorite) TAB_FAVORITES else TAB_LIVE)
            if (channel.isFavorite) scrollFavoritesToStreamId(channel.streamId)
            return
        }
        if (miniPlayerExpandedFullScreen) collapseMiniPlayerFromFullScreen()
        pendingScrollToCurrent = true
        scrollWhatsOnNowToStreamId(channel.streamId)
        if (!channel.isFavorite) return
        binding.tabLayout.getTabAt(TAB_FAVORITES)?.select()
        showFavorites()
        scrollFavoritesToStreamId(channel.streamId)
    }

    private fun revealRemindedMerged(channel: com.iptvapp.data.local.entities.MergedChannelEntity) {
        if (miniPlayerExpandedFullScreen) collapseMiniPlayerFromFullScreen()
        if (!providersTabShown) {
            phone?.select(if (channel.isFavorite) TAB_FAVORITES else TAB_LIVE)
            return
        }
        providersTabVisitedSinceTabSwitch = false
        if (binding.tabLayout.selectedTabPosition == TAB_PROVIDERS) showAllProviders()
        else binding.tabLayout.getTabAt(TAB_PROVIDERS)?.select()
    }

    companion object {
        /** Long-press menu entry: every copy of the channel across providers (ChannelSourcesDialog). */
        const val ALL_SOURCES = "All Sources"
        const val EXTRA_JUMP_TO_STREAM_ID = "jump_to_stream_id"
        const val EXTRA_JUMP_SERVER_INDEX = "jump_server_index"
        /** A CineNavBar.Place to go to (the guide's bar on a phone in Cinematic). */
        const val EXTRA_PLACE = "cine_place"

        // Extras, the pre-v6.96 extra, or mktv://tune/<id>. mktv://play is a different handoff
        // (it opens the full-screen player) and is intentionally not read here.
        fun streamIdFromJumpIntent(intent: Intent?): Int {
            if (intent == null) return -1
            val extra = intent.getIntExtra(EXTRA_JUMP_TO_STREAM_ID, -1).takeIf { it >= 0 }
                ?: intent.getIntExtra("open_stream_id", -1).takeIf { it >= 0 }
            if (extra != null) return extra
            val uri = intent.data ?: return -1
            if (uri.scheme != "mktv" || uri.host != "tune") return -1
            return uri.lastPathSegment?.toIntOrNull()?.takeIf { it >= 0 } ?: -1
        }

        // Tab positions — must match the TabItem order in activity_home.xml (portrait AND
        // landscape). Every position check goes through these; scattering raw indices is what
        // made the last reorder (Providers moving next to Favorites) so error-prone, and had
        // already left observeTabVisibility hiding the WRONG tabs after an earlier reorder.
        const val TAB_HOME = 0
        const val TAB_FAVORITES = 1
        const val TAB_PROVIDERS = 2
        const val TAB_LIVE = 3
        const val TAB_CATEGORIES = 4
        const val TAB_MOVIES = 5
        const val TAB_SERIES = 6
        const val TAB_GUIDE = 7
        const val TAB_HISTORY = 8
    }

    private fun setupLandscapeSidebar() {
        val root = binding.root
        fun btn(id: Int) = root.findViewById<android.widget.Button?>(id)
        val tabs = listOf(
            btn(R.id.landBtnHome) to TAB_HOME,
            btn(R.id.landBtnFavorites) to TAB_FAVORITES,
            btn(R.id.landBtnProviders) to TAB_PROVIDERS,
            btn(R.id.landBtnLive) to TAB_LIVE,
            btn(R.id.landBtnCategories) to TAB_CATEGORIES,
            btn(R.id.landBtnMovies) to TAB_MOVIES,
            btn(R.id.landBtnSeries) to TAB_SERIES,
            btn(R.id.landBtnGuide) to TAB_GUIDE,
            btn(R.id.landBtnWatching) to TAB_HISTORY
        )
        tabs.forEach { (button, index) ->
            button?.setOnClickListener {
                binding.tabLayout.getTabAt(index)?.select()
                tabs.forEach { (b, _) -> paintSidebarLabel(b, active = b === button) }
            }
        }
        // Landscape previously only had an undiscoverable long-press-the-sidebar-entry
        // gesture to refresh (no visible icon at all, unlike portrait's btnRefreshProviders)
        // — landBtnRefreshProviders is a real visible icon button now. Long-press is kept too.
        // Mode-aware to match btnRefreshProviders' own handler — this used to always refresh
        // Live channels even while landscape was showing Movies/Series (before the
        // Live/Movies/Series mode row existed here at all).
        val refreshProviders = {
            when (providersMode) {
                ProvidersMode.MOVIES -> {
                    viewModel.refreshMergedVod()
                    Toast.makeText(this, "Refreshing all providers' movies…", Toast.LENGTH_SHORT).show()
                }
                ProvidersMode.SERIES -> {
                    viewModel.refreshMergedSeries()
                    Toast.makeText(this, "Refreshing all providers' series…", Toast.LENGTH_SHORT).show()
                }
                ProvidersMode.LIVE -> {
                    viewModel.refreshMergedChannels()
                    Toast.makeText(this, "Refreshing all providers…", Toast.LENGTH_SHORT).show()
                }
            }
        }
        binding.root.findViewById<android.widget.ImageButton?>(R.id.landBtnRefreshProviders)?.setOnClickListener {
            refreshProviders()
        }
        binding.root.findViewById<android.widget.Button?>(R.id.landBtnProviders)?.setOnLongClickListener {
            refreshProviders()
            true
        }
        binding.tabLayout.addOnTabSelectedListener(object : com.google.android.material.tabs.TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: com.google.android.material.tabs.TabLayout.Tab?) {
                val idx = tab?.position ?: return
                tabs.forEach { (b, i) -> paintSidebarLabel(b, active = i == idx) }
            }
            override fun onTabUnselected(tab: com.google.android.material.tabs.TabLayout.Tab?) {}
            override fun onTabReselected(tab: com.google.android.material.tabs.TabLayout.Tab?) {
                when {
                    // Auto-collapsed after picking something to play — bring the channel
                    // list straight back (not categories), scrolled to what's playing.
                    contentColumnCollapsed -> expandContentColumnToChannels()
                    // Otherwise it's "go back" from a drilled-into category's channel list
                    // up to that tab's category list. Tabs with no categories (Series/
                    // History/Guide) have nothing to go back to.
                    tab?.position in listOf(TAB_LIVE, TAB_CATEGORIES, TAB_MOVIES) -> landscapeShowCategoriesMode()
                    tab?.position == TAB_FAVORITES -> showFavorites()
                    tab?.position == TAB_PROVIDERS -> stepBackProvidersOneLevel()
                }
            }
        })
        // Sync initial highlight to tab 0 (Favorites)
        paintSidebarLabel(btn(R.id.landBtnFavorites), active = true)
    }

    // A landscape sidebar label: the accent when it's the active tab — drawn as a gradient across
    // the text when the accent is a gradient preset — plain grey otherwise. Every highlight change
    // goes through here: a gradient is a paint shader, which a plain setTextColor wouldn't clear.
    private fun paintSidebarLabel(button: android.widget.Button?, active: Boolean) {
        button ?: return
        if (active) com.iptvapp.util.AccentText.apply(button, currentAccent, currentAccentEnd)
        else com.iptvapp.util.AccentText.plain(button, 0xFFAAAAAA.toInt())
    }

    /** The car box's columns, and a phone's in Classic. A phone in Cinematic has its own frame, turned or not. */
    private fun isLandscapeMode() = !cinePhone &&
        resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE

    // Live/Categories/Movies (tabs 1-3) drill down: tap a category to replace rvCategories
    // with rvChannels in the same column; tap the sidebar tab again to come back. Series/
    // History/Favorites/Guide have no categories, so they go straight to "channels" mode.
    private fun landscapeShowCategoriesMode() {
        if (!isLandscapeMode()) return
        scheduleContentAutoCollapse()
        contentColumnCollapsed = false
        binding.root.findViewById<View?>(R.id.categoriesColumn)?.visibility = View.VISIBLE
        binding.root.findViewById<View?>(R.id.categoriesDivider)?.visibility = View.VISIBLE
        binding.root.findViewById<View?>(R.id.miniEpgDetails)?.visibility = View.VISIBLE
        binding.rvCategories.visibility = View.VISIBLE
        // Toggling the SwipeRefreshLayout wrapper, not just the RecyclerView inside it — GONE on
        // the inner view alone would leave the (weighted, layout_height=0dp) wrapper still
        // occupying its share of the column as blank space and still intercepting swipe gestures.
        binding.swipeRefreshChannels?.visibility = View.GONE
        val cats = when (binding.tabLayout.selectedTabPosition) {
            TAB_LIVE -> viewModel.liveCategories.value
            TAB_CATEGORIES -> viewModel.favoriteLiveCategories.value
            TAB_MOVIES -> viewModel.vodCategories.value
            else -> emptyList()
        }
        resizeCategoriesColumnToContent(cats)
    }

    private fun landscapeShowChannelsMode() {
        if (!isLandscapeMode()) return
        scheduleContentAutoCollapse()
        contentColumnCollapsed = false
        binding.root.findViewById<View?>(R.id.categoriesColumn)?.visibility = View.VISIBLE
        binding.root.findViewById<View?>(R.id.categoriesDivider)?.visibility = View.VISIBLE
        binding.root.findViewById<View?>(R.id.miniEpgDetails)?.visibility = View.VISIBLE
        binding.rvCategories.visibility = View.GONE
        binding.swipeRefreshChannels?.visibility = View.VISIBLE
        val col = binding.root.findViewById<View?>(R.id.categoriesColumn) ?: return
        val params = col.layoutParams as? android.widget.LinearLayout.LayoutParams ?: return
        params.width = 0
        // Was weight=2 (matching the categories column's own default) — narrower now so the
        // mini player (weight=3, unchanged) doesn't lose any of its own share of the row.
        params.weight = 1f
        col.layoutParams = params
    }

    private var contentColumnCollapsed = false
    private val contentAutoCollapseHandler = Handler(Looper.getMainLooper())
    private val contentAutoCollapseRunnable = Runnable { collapseContentColumn() }

    // The inline channel list (sidebar) auto-collapses 20s after picking something to play,
    // giving the mini player the full row width — tapping the (already-selected) sidebar tab
    // again brings it straight back to the channel list (not categories), scrolled to whatever's
    // currently playing, since that's what the user just came from. The mini player's now-
    // playing EPG overlay (channel name + what's-on-now text/progress) collapses at the same
    // time, on every tab — not just Favorites; the right-side genre-sort column is the one
    // Favorites-only exception, gated separately in setGenreFilterVisible instead of by this
    // timer, since it should never show at all outside Favorites regardless of collapse state.
    private fun scheduleContentAutoCollapse() {
        contentAutoCollapseHandler.removeCallbacks(contentAutoCollapseRunnable)
        contentAutoCollapseHandler.postDelayed(contentAutoCollapseRunnable, 20_000L)
        // Same "user just did something" signal drives both timers — see
        // scheduleIdleFullscreenExpand's own kdoc for why this reuses this call site instead of
        // being wired in separately everywhere.
        scheduleIdleFullscreenExpand()
    }

    private fun cancelContentAutoCollapse() {
        contentAutoCollapseHandler.removeCallbacks(contentAutoCollapseRunnable)
        cancelIdleFullscreenExpand()
    }

    // Screensaver-style idle-expand, mirroring TV's own 60s "sitting idle -> hide chrome, mini
    // player fills the screen" behavior (see TvHomeActivity.expandMiniPlayerFullScreen's kdoc) —
    // NOT a PlayerActivity launch (that was the first cut of this, corrected per explicit
    // follow-up request: "I don't want to open the full screen. I just want the mini player to
    // expand to full screen"). Stays on HomeActivity, just hides the sidebar/categories column
    // the same way TV hides its left panel/footer, letting the existing mini player fill the
    // freed space. 30s (phone's own request, vs. TV's 60s) and landscape-only (phone's Home
    // screen isn't usable single-handed portrait the way TV's remote is, so this only makes
    // sense once the mini player already has real screen real estate to grow into). Live
    // channels only, matching TV's own scope and scheduleContentAutoCollapse's neighboring VOD
    // exclusion — a VOD title mid-playback expanding on its own would be a much bigger surprise
    // than a live channel doing the same. Reset alongside the exact same interaction signals
    // scheduleContentAutoCollapse already resets on, so both timers share one "user is actively
    // doing something" definition instead of drifting into two different notions of idle.
    private val idleFullscreenHandler = Handler(Looper.getMainLooper())
    private val idleFullscreenRunnable = Runnable { expandMiniPlayerFullScreen() }
    private var miniPlayerExpandedFullScreen = false

    private fun scheduleIdleFullscreenExpand() {
        idleFullscreenHandler.removeCallbacks(idleFullscreenRunnable)
        if (miniPlayerExpandedFullScreen) collapseMiniPlayerFromFullScreen()
        if (isLandscapeMode() && !currentMiniIsVod && currentMiniUrl.isNotEmpty()) {
            idleFullscreenHandler.postDelayed(idleFullscreenRunnable, 30_000L)
        }
    }

    private fun cancelIdleFullscreenExpand() {
        idleFullscreenHandler.removeCallbacks(idleFullscreenRunnable)
    }

    // Hides the sidebar and categories column, same idea as collapseContentColumn but going all
    // the way — that function still leaves the vertical nav sidebar (topBar) on screen, this
    // hides it too so the mini player is the only thing showing, edge to edge. A single tap
    // anywhere on the mini player while expanded just restores the chrome (see
    // miniPlayerView's click listener) rather than launching PlayerActivity — going fullscreen
    // in the separate-Activity sense is still available via the explicit Fullscreen button, this
    // is purely a "less chrome while idle" mode like TV's.
    private fun expandMiniPlayerFullScreen() {
        if (!isLandscapeMode() || currentMiniIsVod || currentMiniUrl.isEmpty()) return
        miniPlayerExpandedFullScreen = true
        binding.topBar.visibility = View.GONE
        binding.root.findViewById<View?>(R.id.categoriesColumn)?.visibility = View.GONE
        binding.root.findViewById<View?>(R.id.categoriesDivider)?.visibility = View.GONE
        binding.root.findViewById<View?>(R.id.miniEpgDetails)?.visibility = View.GONE
    }

    private fun collapseMiniPlayerFromFullScreen() {
        if (!miniPlayerExpandedFullScreen) return
        miniPlayerExpandedFullScreen = false
        binding.topBar.visibility = View.VISIBLE
        // Restoring through the normal channels-mode path (not just flipping categoriesColumn
        // back to VISIBLE directly) so the column's own weight/adapter state comes back exactly
        // as landscapeShowChannelsMode/collapseContentColumn already manage it, rather than a
        // second, parallel restore path that could drift out of sync with those over time.
        expandContentColumnToChannels()
    }

    private fun collapseContentColumn() {
        if (!isLandscapeMode()) return
        binding.root.findViewById<View?>(R.id.categoriesColumn)?.visibility = View.GONE
        binding.root.findViewById<View?>(R.id.categoriesDivider)?.visibility = View.GONE
        // Only the what's-on-now text/progress collapses — tvMiniChannelName (the currently-
        // playing channel's name, a sibling outside miniEpgDetails) stays visible at all times;
        // an earlier version collapsed the whole miniEpgOverlay group including the channel
        // name, which wasn't wanted.
        binding.root.findViewById<View?>(R.id.miniEpgDetails)?.visibility = View.GONE
        contentColumnCollapsed = true
    }

    private fun expandContentColumnToChannels() {
        landscapeShowChannelsMode()
        if (binding.rvChannels.adapter === channelAdapter) {
            binding.rvChannels.post {
                val pos = channelAdapter.currentList.indexOfFirst { it.streamId == currentMiniStreamId }
                if (pos >= 0) (binding.rvChannels.layoutManager as? LinearLayoutManager)
                    ?.scrollToPositionWithOffset(pos, 0)
            }
        }
        scheduleContentAutoCollapse()
    }

    // Gradient-preset accents (Sunset/Ocean/etc., picked in Settings) render as a real gradient
    // wherever this screen can show one: the tab indicator bar (TabLayout.setSelectedTabIndicator
    // accepts an arbitrary Drawable), the accent-colored labels — the mini player's now-playing
    // line, Timeline view, the active landscape sidebar tab — as a gradient across the text
    // (AccentText), and the selected genre chips (buildGenreChipView). The progress spinners and
    // bar only take a single tint, so they stay on the gradient's start color like a plain pick.
    // Focus rings / every list row's selected-state background across 14 layout files remain a
    // separate, much bigger task.
    private fun applyAccent(colorInt: Int, gradientEndColorInt: Int? = null) {
        currentAccent = colorInt
        currentAccentEnd = gradientEndColorInt
        if (gradientEndColorInt != null) {
            val gradient = android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(colorInt, gradientEndColorInt)
            )
            binding.tabLayout.setSelectedTabIndicator(gradient)
        } else {
            binding.tabLayout.setSelectedTabIndicatorColor(colorInt)
        }
        val csl = android.content.res.ColorStateList.valueOf(colorInt)
        binding.miniPlayerProgress?.indeterminateTintList = csl
        binding.progressBar?.indeterminateTintList = csl
        binding.miniEpgProgress?.progressTintList = csl
        binding.tvMiniEpg?.let { com.iptvapp.util.AccentText.apply(it, colorInt, gradientEndColorInt) }
        binding.btnTimelineViewRow?.let { com.iptvapp.util.AccentText.apply(it, colorInt, gradientEndColorInt) }
        // Re-highlight the active sidebar button (landscape layouts only)
        val tabIdx = binding.tabLayout.selectedTabPosition
        val sidebarMap = listOf(
            R.id.landBtnHome to TAB_HOME, R.id.landBtnFavorites to TAB_FAVORITES, R.id.landBtnProviders to TAB_PROVIDERS,
            R.id.landBtnLive to TAB_LIVE, R.id.landBtnCategories to TAB_CATEGORIES,
            R.id.landBtnMovies to TAB_MOVIES, R.id.landBtnSeries to TAB_SERIES,
            R.id.landBtnGuide to TAB_GUIDE, R.id.landBtnWatching to TAB_HISTORY
        )
        sidebarMap.forEach { (id, idx) ->
            paintSidebarLabel(binding.root.findViewById(id), active = idx == tabIdx)
        }
        // Studio Rack carry-over (v6.84): selected tab label, catalog-sync bar, Live/Movies/Series
        // mode buttons, channel rows' show-progress bar and the status strip's dot all follow the
        // accent too.
        binding.tabLayout.setTabTextColors(getColor(R.color.rack_text_muted), colorInt)
        // setTabTextColors redraws every tab, and Material shows each one again while doing it.
        reapplyHiddenTabs()
        binding.syncProgressBar?.progressTintList = csl
        setProvidersModeButtonHighlight()
        if (::channelAdapter.isInitialized) channelAdapter.setAccent(colorInt, gradientEndColorInt)
        if (::guideAdapter.isInitialized) guideAdapter.setAccent(com.iptvapp.util.RackAccent.Accent(colorInt, gradientEndColorInt))
        phone?.restyle()
        paintMiniListen()
        binding.homeStatusDot?.background = android.graphics.drawable.GradientDrawable(
            android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
            intArrayOf(colorInt, gradientEndColorInt ?: colorInt)
        ).apply { shape = android.graphics.drawable.GradientDrawable.OVAL }
    }

    // The status strip under the top bar (v6.84, carried over from Settings): which provider is
    // active, how many channels it has, when the guide last refreshed. "Now playing" mirrors the
    // mini player's own channel label (wired once in onCreate). Refreshed on every onResume, which
    // covers coming back from Settings after switching providers or refreshing the guide.
    private fun updateHomeStatusStrip() {
        if (binding.homeStatusStrip == null) return
        lifecycleScope.launch {
            val activeIndex = prefs.activeServerIndex.first()
            val extras = prefs.getExtraServersWithNick()
            val active = extras.getOrNull(activeIndex)
            val provider = active?.let { it.getOrElse(3) { "" }.ifEmpty { it.getOrElse(1) { "" } } }
                ?: prefs.serverNickname.first().ifEmpty { prefs.credentials.first().username }
            binding.tvHomeStatusProvider?.text = provider.ifEmpty { "—" }
            val count = try {
                if (active == null) db.channelDao().getCount()
                else db.mergedChannelDao().getServerSummaries().first()
                    .firstOrNull { it.serverIndex == activeIndex }?.channelCount ?: 0
            } catch (_: Exception) { null }
            binding.tvHomeStatusChannels?.text =
                count?.let { java.text.NumberFormat.getIntegerInstance().format(it.toLong()) } ?: "—"
            val lastEpg = prefs.lastEpgRefreshTime.first()
            binding.tvHomeStatusGuide?.text = when {
                lastEpg <= 0L -> "Never"
                android.text.format.DateUtils.isToday(lastEpg) ->
                    java.text.SimpleDateFormat("h:mm a", java.util.Locale.getDefault()).format(java.util.Date(lastEpg))
                else -> java.text.SimpleDateFormat("MMM d", java.util.Locale.getDefault()).format(java.util.Date(lastEpg))
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // Channel menus label Add/Remove Top Favorites from this copy of the list.
        lifecycleScope.launch { runCatching { com.iptvapp.data.home.TopFavoritesStore.load(prefs) } }
        // Back from Customize Home: Card Density & Size may have changed (the adapter rebuilds its cards only then).
        lifecycleScope.launch { homeAdapter.density = prefs.cardDensity.first(); if (cinematic) styleCineRows(cineRows) }
        // Here rather than onNewIntent: a phone Guide press that had to recreate this screen
        // arrives through onCreate instead.
        if (intent.getBooleanExtra(TvHomeActivity.EXTRA_REMOTE_GUIDE, false)) {
            intent.removeExtra(TvHomeActivity.EXTRA_REMOTE_GUIDE)
            remoteGuide()
        }
        // The bar on the guide was used to go somewhere else.
        intent.getStringExtra(EXTRA_PLACE)?.let { name ->
            intent.removeExtra(EXTRA_PLACE)
            com.iptvapp.ui.cinematic.CineNavBar.Place.entries.firstOrNull { it.name == name }?.let { phone?.go(it) }
        }
        // A paired car box: a channel the phone picked while another screen was in front plays
        // now that home is back.
        com.iptvapp.remote.RemoteControlServer.pendingTune?.takeIf { com.iptvapp.remote.CarBoxPairing.isListening() }?.let { name ->
            val exact = com.iptvapp.remote.RemoteControlServer.pendingTuneTarget
            com.iptvapp.remote.RemoteControlServer.pendingTune = null
            com.iptvapp.remote.RemoteControlServer.pendingTuneTarget = null
            // The resume further down would start the last channel again over this one; it reads
            // and clears this flag later in this same onResume (unless a tune already owns the
            // player and it returns first, which would leave the flag set for the next resume).
            if (!tuneInFlight) suppressMiniAutoResume = true
            lifecycleScope.launch { remoteTune(name, exact) }
        }
        // Back from watching something: Continue Watching and Recently Watched have moved on.
        if (binding.tabLayout.selectedTabPosition == TAB_HOME && binding.rvChannels.adapter === homeListAdapter) refreshHome()
        lifecycleScope.launch {
            val endHex = prefs.accentColorEnd.first()
            applyAccent(
                // A bad saved value (old build, restored backup) falls back instead of crashing.
                com.iptvapp.util.AccentColors.startOrDefault(prefs.accentColor.first()),
                com.iptvapp.util.AccentColors.parseOrNull(endHex)
            )
        }
        // Cheap, always-visible reminder of which server/account is currently active — useful
        // after adding/switching between multiple servers, where otherwise nothing in the
        // main channel list surfaces which one you're actually on.
        lifecycleScope.launch {
            val nickname = prefs.serverNickname.first()
            binding.etSearch.hint = if (nickname.isNotBlank()) "Search ($nickname)…" else "Search…"
        }
        updateHomeStatusStrip()
        com.iptvapp.update.UpdateChecker(this).resumeCheck(lifecycleScope)
        // A tap can resume this screen without onNewIntent. The channel id was saved at tap time.
        handleJumpToChannelExtra()
        if (pendingJumpStreamId >= 0 && miniPlayer != null) consumePendingJump()
        if (tuneInFlight) return
        if (suppressMiniAutoResume) {
            // Returning from the guide grid with an explicit channel choice — don't override it
            suppressMiniAutoResume = false
            return
        }
        // Still listening (onStart checked the service): leave the mini player stopped.
        if (miniListening) return
        if (phone != null) {
            resumePhone()
            return
        }
        lifecycleScope.launch {
            // Cold-boot merged-channel resume is handled by loadLastWatchedChannel() (called
            // from onStart, which always runs before this), so currentMiniUrl is already
            // populated by the time this coroutine runs — no need to duplicate that check here.
            val recent = viewModel.getRecentChannel()
            val isLive = currentMiniUrl.isNotEmpty() && !currentMiniIsVod
            // currentMiniStreamId == -1 alone doesn't mean "no primary channel is playing" — a
            // merged channel legitimately uses -1 too (see LiveChannelRow/MergedChannelEntity
            // kdoc), so without the currentMiniServerIndex == -1 check this would treat an
            // already-resumed merged channel as "different from recent" and overwrite it here.
            when {
                // A movie is no channel, so it never is the recent one: it goes on, as on the TV. It
                // used to give way to the last channel each time another screen had been open.
                currentMiniIsVod && currentMiniUrl.isNotEmpty() -> playMiniOn()
                recent != null && recent.streamId != currentMiniStreamId && currentMiniServerIndex == -1 -> playInMiniPlayer(recent)
                isLive -> {
                    // Re-prepare so ExoPlayer re-fetches the manifest and starts at the real live edge
                    miniPlayer?.setMediaItem(androidx.media3.common.MediaItem.fromUri(currentMiniUrl))
                    miniPlayer?.prepare()
                    miniPlayer?.playWhenReady = true
                }
                else -> playMiniOn()
            }
        }
    }

    /** The movie in the small player was paused when this screen was left, or came back so from full screen: it stays so. */
    private var miniMoviePaused = false

    /** What the small player holds, from where it was. Full screen, or an error, leaves it stopped: play alone did nothing then. */
    private fun playMiniOn() {
        val p = miniPlayer ?: return
        if (p.playbackState == Player.STATE_IDLE && p.mediaItemCount > 0) p.prepare()
        if (!miniMoviePaused) p.play()
    }

    override fun onStart() {
        super.onStart()
        com.iptvapp.support.SupportPlayer.register(supportMini)
        com.iptvapp.util.ConnectionGate.addListener(miniConnectionListener)
        // Listening from the mini player carries on while the app is away. Anything else — an
        // audio-only session from the full-screen player, or listening that was stopped from the
        // notification meanwhile — ends here, since the mini player is about to take the stream.
        if (!(miniListening && com.iptvapp.service.AudioOnlyService.running.value)) {
            if (miniListening) {
                miniListening = false
                miniListeningTitle = null
                paintMiniListen()
            }
            com.iptvapp.service.AudioOnlyService.stop(this)
        }
        if (miniPlayer == null) {
            initMiniPlayer()
            phone?.playerMade()
        } else if (phone == null) {
            val isLive = currentMiniUrl.isNotEmpty() && !currentMiniIsVod
            if (!isLive) {
                // VOD: resume from current position; live streams handled in onResume
                playMiniOn()
            }
        }
        // Back in front: the guide on screen is redrawn and any top-up onStop cut short carries on.
        viewModel.refreshEpgDisplay()
    }

    override fun onDestroy() {
        super.onDestroy()
        com.iptvapp.remote.CarBoxPairing.homeClosed(this)
        com.iptvapp.ui.guide.GuidePreview.closed(this)
        cancelContentAutoCollapse()
        // Survives into the next HomeActivity instance via the ViewModel when this destroy
        // is a rotation-triggered recreation (a true app exit just leaves this unread, since
        // a fresh launch gets a brand new ViewModel with this field null by default).
        if (currentMiniUrl.isNotEmpty()) {
            viewModel.savedMiniPlayerState = HomeViewModel.MiniPlayerState(
                url = currentMiniUrl,
                title = currentMiniTitle,
                streamId = currentMiniStreamId,
                isVod = currentMiniIsVod,
                positionMs = miniPlayer?.currentPosition ?: 0L,
                serverIndex = currentMiniServerIndex,
                mergedStreamId = currentMiniMergedStreamId,
                wanted = miniWanted
            )
        }
        com.iptvapp.ui.player.StreamSlot.release(miniPlayer)
        miniPlayer = null
    }

    override fun onStop() {
        super.onStop()
        com.iptvapp.support.SupportPlayer.unregister(supportMini)
        takeover.clear()
        com.iptvapp.util.ConnectionGate.removeListener(miniConnectionListener)
        miniWaiter.end()
        playerOpenedAtMs = -com.iptvapp.ui.player.StreamSlot.OPENS_WITHIN_MS
        // No Home refreshes while hidden; onResume starts them again on HOME.
        homeRefreshJob?.cancel()
        phone?.keepPlace()
        leftForPlayer = com.iptvapp.ui.player.PlayerActivity.opened
        if (!isChangingConfigurations) {
            // Leaving the screen (background, or another screen on top). A live channel is stopped,
            // not paused: a paused live stream kept its decoder and its connection to the provider
            // open — on a one-connection account that blocks the next play. onResume re-prepares it
            // at the live edge, as it already did. Video on demand pauses, to resume in place.
            // Background listening is AudioOnlyService's job, not the mini player's.
            miniMoviePaused = currentMiniIsVod && miniPlayer?.playWhenReady == false
            if (currentMiniIsVod) {
                miniPlayer?.pause()
            } else {
                miniPlayJob?.cancel() // a retry waiting out its backoff would restart it in the background
                miniPlayer?.stop()
            }
            // Guide requests belong to this screen being in front; onStart picks them up again.
            viewModel.cancelEpgLoads()
        }
    }

    private fun initMiniPlayer() {
        // Without an explicit User-Agent, ExoPlayer's built-in HTTP stack sends its own
        // default ("ExoPlayerLib/x.x.x") — some Cloudflare-fronted IPTV CDNs block/reject
        // that on the stream endpoint specifically (even while the API endpoint works fine
        // with the same UA), which surfaced as PARSING_MANIFEST_MALFORMED then a network-
        // error retry loop for one provider's channels. Fullscreen playback (PlayerActivity)
        // already sets a browser-like UA via a custom OkHttpDataSource.Factory; mirror that
        // here so the mini player (which merged-provider channels now launch into first)
        // gets the same treatment.
        val upstreamDataSourceFactory = androidx.media3.datasource.okhttp.OkHttpDataSource.Factory(okHttpClient)
            .setUserAgent("MKTV/${com.iptvapp.BuildConfig.VERSION_NAME} (Linux;Android ${android.os.Build.VERSION.RELEASE}) ExoPlayerLib/1.4.1")
        val mediaSourceFactory = androidx.media3.exoplayer.source.DefaultMediaSourceFactory(this)
            .setDataSourceFactory(upstreamDataSourceFactory)
        // The mini player never applied the Subtitles setting at all (only PlayerActivity/
        // fullscreen did) — a channel with subtitle tracks played silently without them here
        // regardless of the user's Settings > Stream choice. Same track-selector setup as
        // PlayerActivity.buildPlayer, so the two players agree on whether subtitles show.
        val subtitlesEnabled = prefs.subtitlesEnabledNow()
        val preferredSubtitleLanguage = prefs.preferredSubtitleLanguageNow()
        val preferredAudioLanguage = prefs.preferredAudioLanguageNow()
        val miniTrackSelector = androidx.media3.exoplayer.trackselection.DefaultTrackSelector(this).apply {
            parameters = buildUponParameters()
                .setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_TEXT, !subtitlesEnabled)
                .setSelectUndeterminedTextLanguage(subtitlesEnabled)
                .apply { if (preferredAudioLanguage.isNotBlank()) setPreferredAudioLanguage(preferredAudioLanguage) }
                .apply { if (subtitlesEnabled && preferredSubtitleLanguage.isNotBlank()) setPreferredTextLanguage(preferredSubtitleLanguage) }
                .build()
        }
        miniPlayer = ExoPlayer.Builder(this)
            .setMediaSourceFactory(mediaSourceFactory)
            .setTrackSelector(miniTrackSelector)
            .build().also { player ->
            com.iptvapp.ui.player.StreamSlot.watch(player)
            binding.miniPlayerView.player = player
            player.addListener(object : Player.Listener {
                override fun onPlaybackStateChanged(state: Int) {
                    // Catch-all for the other play paths (resume, retries, cast handoff…): the mini
                    // player starting to load means video is back, so listening is over.
                    if (state == Player.STATE_BUFFERING && miniListening) stopMiniListening(resumeVideo = false)
                    binding.miniPlayerProgress.visibility =
                        if (state == Player.STATE_BUFFERING) View.VISIBLE else View.GONE
                    val clock = android.os.SystemClock.elapsedRealtime()
                    if (state == Player.STATE_READY) { miniSteady.onReady(clock); miniAccountInUseNoticeUrl = ""; takeover.clear(); miniWaiter.end() }
                    else miniSteady.onNotReady(clock)
                    // The provider closed a live stream without an error: the picture just stood still.
                    if (state == Player.STATE_ENDED && !currentMiniIsVod) retryMini()
                    // One reliability outcome per channel selection (guarded below) — reflects
                    // real usage, not just an explicit "check favorites health" ping.
                    if (state == Player.STATE_READY && !currentMiniIsVod &&
                        lastReliabilityOutcomeStreamId != currentMiniStreamId
                    ) {
                        lastReliabilityOutcomeStreamId = currentMiniStreamId
                        val streamId = currentMiniStreamId
                        lifecycleScope.launch { viewModel.recordChannelOutcome(streamId, true) }
                    }
                }
                override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                    com.iptvapp.IptvApplication.logPlaybackEvent(
                        applicationContext,
                        "MINI PLAYER ERROR: isVod=$currentMiniIsVod streamId=$currentMiniStreamId " +
                            "errorCode=${error.errorCodeName} cause=${error.cause?.javaClass?.simpleName} " +
                            "message=${error.message} retryCount=$miniRetryCount url=$currentMiniUrl"
                    )
                    if (com.iptvapp.util.StreamErrors.isAccountInUse(error)) takeover.refused(currentMiniUrl, certain = true)
                    // A confirmed local outage: nothing is scored, no retry is spent and no provider changes.
                    com.iptvapp.util.ConnectionGate.suspect(this@HomeActivity)
                    if (com.iptvapp.util.ConnectionGate.isOffline(this@HomeActivity)) {
                        if (currentMiniUrl.isEmpty()) return
                        miniPlayJob?.cancel()
                        miniWaiter.enter()
                        return
                    }
                    if (!currentMiniIsVod && lastReliabilityOutcomeStreamId != currentMiniStreamId &&
                        !com.iptvapp.util.StreamErrors.isAccountInUse(error)
                    ) {
                        lastReliabilityOutcomeStreamId = currentMiniStreamId
                        val streamId = currentMiniStreamId
                        lifecycleScope.launch {
                            if (!com.iptvapp.util.ConnectionGate.excused(applicationContext)) viewModel.recordChannelOutcome(streamId, false)
                        }
                    }
                    retryMini()
                }

                private fun retryMini() {
                    if (currentMiniUrl.isEmpty() || miniListening || takeover.asking) return
                    if (miniSteady.onTrouble(android.os.SystemClock.elapsedRealtime()) || takeover.freeing) miniRetryCount = 0
                    // Previously just silently stopped retrying here with no indication why — see
                    // PlayerActivity.scheduleRetry's identical failover addition for the full
                    // reasoning (name-matched cross-provider switch after retries are exhausted).
                    if (miniRetryCount >= 5) {
                        // "Freeze recovery" is off: this source or none.
                        if (currentMiniIsVod || !prefs.autoBackupFeedNow()) return
                        val title = currentMiniTitle
                        val fromServerIndex = currentMiniServerIndex
                        miniPlayJob?.cancel()
                        miniPlayJob = lifecycleScope.launch {
                            val fromId = if (fromServerIndex == -1) currentMiniStreamId else currentMiniMergedStreamId
                            val match = try {
                                viewModel.findFailoverChannel(title, fromServerIndex, protectRecordings = true, tried = miniLeft.lately())
                            } catch (_: Exception) { null } ?: return@launch
                            val (matchServerIndex, matchStreamId, matchName) = match
                            val url = try {
                                if (matchServerIndex == -1) viewModel.getLiveStreamUrl(matchStreamId)
                                else viewModel.getMergedLiveStreamUrl(matchServerIndex, matchStreamId)
                            } catch (_: Exception) { return@launch }
                            // The viewer moved on, or the connection dropped, while this was looking.
                            if (currentMiniTitle != title || currentMiniServerIndex != fromServerIndex) return@launch
                            if (com.iptvapp.util.ConnectionGate.isOffline(this@HomeActivity)) {
                                miniWaiter.enter()
                                return@launch
                            }
                            // Checked again just before switching: a recording may have started meanwhile.
                            if (!viewModel.backupTargetAllowed(matchServerIndex, fromServerIndex)) return@launch
                            if (currentMiniTitle != title || currentMiniServerIndex != fromServerIndex) return@launch
                            // Two dead copies don't take turns for ever: this one isn't gone back to for a while.
                            miniLeft.left(fromServerIndex, fromId)
                            currentMiniServerIndex = matchServerIndex
                            currentMiniStreamId = if (matchServerIndex == -1) matchStreamId else -1
                            currentMiniMergedStreamId = if (matchServerIndex == -1) -1 else matchStreamId
                            currentMiniTitle = matchName
                            currentMiniUrl = url
                            freshMini()
                            binding.tvMiniChannelName.text = matchName
                            miniPlayer?.let {
                                it.setMediaItem(androidx.media3.common.MediaItem.fromUri(url))
                                it.prepare()
                            }
                        }
                        return
                    }
                    miniRetryCount++
                    miniPlayJob?.cancel()
                    miniPlayJob = lifecycleScope.launch {
                        delay(3000L)
                        miniPlayer?.let {
                            // A movie carries on where it was, a channel from its live edge. Paused stays paused.
                            if (!currentMiniIsVod || it.mediaItemCount == 0) it.setMediaItem(androidx.media3.common.MediaItem.fromUri(currentMiniUrl))
                            it.prepare()
                        }
                    }
                }
            })
        }
        binding.miniPlayerView.setOnClickListener {
            // Idle-expanded (sidebar/categories hidden, mini player filling the screen — see
            // expandMiniPlayerFullScreen's kdoc) — a tap here just restores the chrome and stops,
            // explicitly NOT falling through to a PlayerActivity launch, same as the
            // auto-collapsed case right below it.
            if (miniPlayerExpandedFullScreen) {
                collapseMiniPlayerFromFullScreen()
                scheduleContentAutoCollapse()
                return@setOnClickListener
            }
            // While the sidebar/EPG bar are auto-collapsed (landscape only), the first tap just
            // restores them and stops there — it does NOT also launch fullscreen. A second tap,
            // now that the panels are back (contentColumnCollapsed is false again), falls through
            // to the normal fullscreen-launch behavior below, matching the collapsed state's own
            // request: "tap once to bring back the sidebar/EPG bar, tap again to go fullscreen."
            if (isLandscapeMode() && contentColumnCollapsed) {
                expandContentColumnToChannels()
                return@setOnClickListener
            }
            if (currentMiniUrl.isNotEmpty()) {
                val currentPos = miniPlayer?.currentPosition ?: 0L
                openPlayer(
                    currentMiniUrl, currentMiniTitle, currentMiniStreamId, isVod = currentMiniIsVod, resumeMs = currentPos,
                    serverIndex = currentMiniServerIndex, mergedStreamId = currentMiniMergedStreamId
                )
            }
        }
        binding.btnFullscreen?.setOnClickListener {
            if (currentMiniUrl.isNotEmpty()) {
                val currentPos = miniPlayer?.currentPosition ?: 0L
                openPlayer(
                    currentMiniUrl, currentMiniTitle, currentMiniStreamId, isVod = currentMiniIsVod, resumeMs = currentPos,
                    serverIndex = currentMiniServerIndex, mergedStreamId = currentMiniMergedStreamId
                )
            }
        }
        binding.btnCastMini?.setOnClickListener {
            if (currentMiniUrl.isBlank()) {
                showMiniCastMenu()
            } else {
                showMiniCastMenu()
            }
        }
        when {
            pendingJumpStreamId >= 0 -> consumePendingJump()
            // A phone in Cinematic: the same channel again if it was playing, else only shown.
            phone != null -> {
                val before = restoredMiniState
                restoredMiniState = null
                if (miniListening) phone?.placePlayer()
                if (before == null) loadLastWatchedChannel(quiet = !phoneStartsLive)
                else lifecycleScope.launch {
                    val quiet = !before.wanted || miniListening
                    if (before.serverIndex == -1) viewModel.getChannelById(before.streamId)?.let { playInMiniPlayer(it, quiet) }
                    else viewModel.getMergedChannelByIndexAndId(before.serverIndex, before.mergedStreamId)?.let { playMergedChannel(it, quiet) }
                }
            }
            restoredMiniState != null -> {
                val state = restoredMiniState!!
                restoredMiniState = null
                binding.tvMiniChannelName.text = state.title
                // Rotated while listening: the sound is still playing in AudioOnlyService.
                if (miniListening && com.iptvapp.service.AudioOnlyService.running.value) {
                    paintMiniListen()
                    // Setting the label above hid the extras (headphones included); bring them back.
                    if (!currentMiniIsVod && currentMiniServerIndex == -1 && currentMiniStreamId >= 0) {
                        val sid = currentMiniStreamId
                        lifecycleScope.launch { refreshMiniExtras(sid) }
                    }
                    return
                }
                miniPlayer?.setMediaItem(
                    androidx.media3.common.MediaItem.fromUri(state.url),
                    if (state.isVod) state.positionMs else 0L
                )
                miniPlayer?.prepare()
                miniPlayer?.playWhenReady = true
            }
            else -> loadLastWatchedChannel()
        }
    }

    private fun loadLastWatchedChannel(quiet: Boolean = false) {
        lifecycleScope.launch {
            // Cold-boot merged-channel resume takes priority — getRecentChannel() below only
            // ever reads the primary provider's ChannelEntity table, so a merged channel was
            // always losing this race (initMiniPlayer/onStart runs before onResume's own
            // cold-boot-restore coroutine gets a chance to call playMergedChannel, so this
            // unconditional fallback silently won every time and stomped it with the primary
            // "last watched" channel instead). Same LAST_PLAYED_* DataStore keys onResume reads.
            val lastServerIndex = prefs.lastPlayedServerIndex.first()
            val lastStreamId = prefs.lastPlayedStreamId.first()
            if (lastServerIndex != -1 && lastStreamId != -1) {
                // onCreate's own cold-start auto-refresh (viewModel.refreshMergedChannels(),
                // gated on "at least one extra provider configured" — same condition implied by
                // lastServerIndex != -1 here) wipes and re-inserts that whole server's rows
                // (clearForServer then upsertAll) — a lookup landing in that gap returned null
                // even though the channel is genuinely still there moments later, silently
                // falling through to the wrong (primary) channel below. A short retry window
                // rides out that gap instead of giving up on the very first miss.
                var channel: com.iptvapp.data.local.entities.MergedChannelEntity? = null
                for (attempt in 1..10) {
                    channel = viewModel.getMergedChannelByIndexAndId(lastServerIndex, lastStreamId)
                    if (channel != null) break
                    delay(300)
                }
                if (channel != null) {
                    playMergedChannel(channel!!, quiet)
                    return@launch
                }
            }
            // Primary-provider resume: LAST_PLAYED_* is now updated by every channel change
            // (including PlayerActivity's zap-through-channels D-pad/on-screen changer, not just
            // HomeActivity's own initial tap), so it reflects the actual last-played channel.
            // getRecentChannel()'s "lastWatched DB column" fallback below is only ever touched
            // by markChannelWatched() (Home's own tap handlers) — zapping never updated it, so
            // trusting it first used to silently ignore anything zapped to in the player and
            // revert to whatever was tapped from Home before zapping started.
            if (lastServerIndex == -1 && lastStreamId != -1) {
                val channel = viewModel.getChannelById(lastStreamId)
                if (channel != null) {
                    playInMiniPlayer(channel, quiet)
                    return@launch
                }
            }
            val recent = viewModel.getRecentChannel()
            if (recent != null) {
                playInMiniPlayer(recent, quiet)
            }
        }
    }

    /** [channel], or — when it keeps failing and another copy of the same channel has been
     * playing fine — that copy, with a toast saying so (Settings: Use the most reliable copy).
     * Every primary live tune path goes through this, full screen included, so opening the
     * player directly can't bring back the failing original. */
    private suspend fun reliableCopyOrSelf(channel: ChannelEntity): ChannelEntity {
        if (!prefs.preferReliableCopy.first()) return channel
        val better = viewModel.findMoreReliableCopy(channel.streamId) ?: return channel
        Toast.makeText(this@HomeActivity, "Playing \"${better.name}\" — \"${channel.name}\" has been failing lately", Toast.LENGTH_LONG).show()
        return better
    }

    /** [quiet]: only shown as the channel to watch, nothing plays (a phone in Cinematic). */
    private fun playInMiniPlayer(channel: ChannelEntity, quiet: Boolean = false) {
        // Any tune ends listening first — stop releases the audio stream before this returns, so a
        // one-stream account is never asked for two.
        if (!quiet) stopMiniListening(resumeVideo = false)
        miniWanted = !quiet
        miniPlayJob?.cancel()
        miniWaiter.end()
        freshMini()
        miniPlayJob = lifecycleScope.launch {
            // Substituted inside this job, so whoever awaits miniPlayJob (reminder tunes) waits for
            // the channel that actually plays.
            val requested = channel
            val channel = if (quiet) requested else reliableCopyOrSelf(requested)
            miniSubstitution = if (channel.streamId != requested.streamId) channel.streamId to requested.streamId else null
            if (channel.streamId != requested.streamId) {
                // The click handler highlighted the original in Favorites; move it to this one.
                currentMiniCombinedFavoriteId = "primary:${channel.streamId}"
                combinedFavoriteAdapter.setCurrentlyPlayingId(currentMiniCombinedFavoriteId)
            }
            val url = viewModel.getLiveStreamUrl(channel.streamId)
            // MKTV may have found out meanwhile that it is to open on Live TV: then it plays.
            val quiet = quiet && !phoneStartsLive
            if (!quiet) miniWanted = true
            currentMiniUrl = url
            currentMiniTitle = channel.name
            currentMiniStreamId = channel.streamId
            currentMiniServerIndex = -1
            currentMiniIsVod = false
            viewModel.setCurrentlyPlaying(channel.streamId)
            // Persisted (DataStore, survives process death) separately from ViewModel state —
            // lets a true cold boot route back to wherever this channel actually lives, not
            // just a rotation-triggered recreation (see PreferencesManager.LAST_PLAYED_* kdoc).
            lifecycleScope.launch { prefs.setLastPlayedChannel(-1, channel.streamId) }
            binding.tvMiniChannelName.text = channel.name
            binding.tvPipChannelName?.text = channel.name

            if (!channel.streamIcon.isNullOrBlank()) {
                binding.ivHeroChannelLogo?.visibility = View.VISIBLE
                com.bumptech.glide.Glide.with(this@HomeActivity)
                    .load(channel.streamIcon)
                    .placeholder(com.iptvapp.R.drawable.ph_channel)
                    .error(com.iptvapp.R.drawable.ph_channel)
                    .into(binding.ivHeroChannelLogo!!)
            } else {
                binding.ivHeroChannelLogo?.visibility = View.GONE
            }

            binding.btnHeroWatch?.setOnClickListener {
                val currentPos = miniPlayer?.currentPosition ?: 0L
                openPlayer(
                    currentMiniUrl, currentMiniTitle, currentMiniStreamId, isVod = currentMiniIsVod, resumeMs = currentPos,
                    serverIndex = currentMiniServerIndex, mergedStreamId = currentMiniMergedStreamId
                )
            }

            if (!quiet) miniPlayer?.let {
                it.setMediaItem(MediaItem.fromUri(url))
                it.prepare()
                it.playWhenReady = true
            }
            phone?.placePlayer()
            refreshMiniEpg(channel.streamId)
            startEpgRefreshLoop(channel.streamId)
        }
    }

    private suspend fun refreshMiniEpg(streamId: Int) {
        val epg = viewModel.getEpgText(streamId)
        binding.tvMiniEpg.text = epg
        val desc = viewModel.getMiniEpgDescription(streamId)
        if (desc.isNotBlank()) {
            binding.tvHeroDescription?.text = desc
            binding.tvHeroDescription?.visibility = View.VISIBLE
        } else {
            binding.tvHeroDescription?.visibility = View.GONE
        }
        val progress = viewModel.getMiniEpgProgress(streamId)
        if (progress > 0) {
            binding.miniEpgProgress?.progress = progress
            binding.miniEpgProgress?.visibility = View.VISIBLE
        } else {
            binding.miniEpgProgress?.visibility = View.GONE
        }
        // Readout strip's "Left" cell (v6.85): time to the end of the current show.
        val minutesLeft = viewModel.getMiniEpgMinutesLeft(streamId)
        binding.tvMiniTimeLeft?.text = minutesLeft?.let {
            if (it >= 60) "${it / 60} h ${it % 60} min" else "$it min"
        }
        binding.miniTimeLeftCell?.visibility = if (minutesLeft != null) View.VISIBLE else View.GONE
        phone?.refreshAiring()
        refreshMiniExtras(streamId)
    }

    // ── Mini player extras: REC / Listen, Later on this channel (Quick Zap removed in v7.11) ──

    // Listen from the mini player: its own player let go of the stream and AudioOnlyService plays
    // the channel's sound instead (the headphones button, where the favorite star used to be).
    private var miniListening: Boolean
        get() = viewModel.miniListening
        set(v) { viewModel.miniListening = v }
    // The mini player's channel label when listening started (restored after a rotation).
    private var miniListeningTitle: String?
        get() = viewModel.miniListeningTitle
        set(v) { viewModel.miniListeningTitle = v }
    private var miniRecWatchJob: kotlinx.coroutines.Job? = null
    private var miniRecBlink: android.animation.ObjectAnimator? = null

    /** REC flashes while the playing channel is being recorded, like the full-screen player's dot. */
    private fun watchMiniRecording(streamId: Int) {
        miniRecWatchJob?.cancel()
        // Only while Home is on screen: the collector and the animator stop with it (the finally) and
        // resume from the current state when it comes back.
        miniRecWatchJob = lifecycleScope.launch {
            repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
                try {
                    viewModel.observeActiveRecording(-1, streamId).collect { rec ->
                        setMiniRecBlinking(rec != null && currentMiniStreamId == streamId)
                    }
                } finally {
                    setMiniRecBlinking(false)
                }
            }
        }
    }

    private fun setMiniRecBlinking(on: Boolean) {
        val b = binding.btnMiniRec ?: return
        if (on) {
            if (miniRecBlink == null) miniRecBlink = android.animation.ObjectAnimator.ofFloat(b, "alpha", 1f, 0.2f).apply {
                duration = 600
                repeatMode = android.animation.ValueAnimator.REVERSE
                repeatCount = android.animation.ValueAnimator.INFINITE
                start()
            }
            b.contentDescription = "Recording"
        } else {
            miniRecBlink?.cancel()
            miniRecBlink = null
            b.alpha = 1f
            b.contentDescription = "Record what's on"
        }
    }

    private fun paintMiniListen() {
        binding.btnMiniListen?.apply {
            imageTintList = if (miniListening) android.content.res.ColorStateList.valueOf(currentAccent) else null
            contentDescription = if (miniListening) "Listening — tap to bring the picture back" else "Listen (audio only)"
        }
    }

    /** The mini player stops (releasing its stream on one-connection accounts) and its channel's
     * sound carries on in AudioOnlyService — with the screen off, in other apps, and with
     * notification / lock-screen controls. Live channels only. */
    private fun startMiniListening() {
        if (miniListening || currentMiniUrl.isEmpty() || currentMiniIsVod) return
        // A retry waiting out its backoff would restart video under the audio.
        miniPlayJob?.cancel()
        miniWaiter.end()
        miniPlayer?.stop()
        miniPlayer?.clearMediaItems()
        com.iptvapp.service.AudioOnlyService.play(this, currentMiniUrl, currentMiniTitle, currentMiniServerIndex)
        miniListening = true
        miniListeningTitle = binding.tvMiniChannelName?.text?.toString()
        miniWanted = false
        phone?.placePlayer()
        paintMiniListen()
        Toast.makeText(this, "Listening — the picture is off. Tap the headphones again for video.", Toast.LENGTH_LONG).show()
    }

    /** Ends listening; [resumeVideo] puts the same channel back in the mini player. */
    private fun stopMiniListening(resumeVideo: Boolean) {
        if (!miniListening) return
        com.iptvapp.service.AudioOnlyService.stop(this)
        miniListening = false
        miniListeningTitle = null
        paintMiniListen()
        if (resumeVideo && currentMiniUrl.isNotEmpty()) {
            miniWanted = true
            phone?.placePlayer()
            miniPlayer?.let {
                it.setMediaItem(androidx.media3.common.MediaItem.fromUri(currentMiniUrl))
                it.prepare()
                it.playWhenReady = true
            }
        }
    }

    /** REC, FAV and the next shows for the main-provider live channel in the mini player. */
    private suspend fun refreshMiniExtras(streamId: Int) {
        // Re-checked after every lookup: a channel switch mid-refresh mustn't put this channel's buttons
        // and chips back under the new one (these refreshes run in independent jobs).
        fun stillPlaying() = currentMiniStreamId == streamId && !currentMiniIsVod && currentMiniServerIndex == -1
        if (!stillPlaying()) return
        val channel = viewModel.getChannelById(streamId) ?: return
        if (!stillPlaying()) return
        fun ms(ts: Long) = if (ts < 100_000_000_000L) ts * 1000L else ts
        val time = java.text.SimpleDateFormat("h:mm a", java.util.Locale.US)

        watchMiniRecording(streamId)
        binding.btnMiniRec?.apply {
            visibility = View.VISIBLE
            setOnClickListener {
                lifecycleScope.launch {
                    // Records from now to the end of the show on now (an hour if the guide has none).
                    val now = System.currentTimeMillis()
                    val left = viewModel.getCurrentProgram(streamId)?.let { ms(it.stopTimestamp) - now }
                    startActivity(Intent(this@HomeActivity, com.iptvapp.ui.recordings.RecordingSchedulerActivity::class.java).apply {
                        putExtra(com.iptvapp.ui.recordings.RecordingSchedulerActivity.EXTRA_PREFILL_STREAM_ID, streamId)
                        putExtra(com.iptvapp.ui.recordings.RecordingSchedulerActivity.EXTRA_PREFILL_START_MS, now)
                        putExtra(com.iptvapp.ui.recordings.RecordingSchedulerActivity.EXTRA_PREFILL_DURATION_MS,
                            left?.takeIf { it > 0L } ?: 60 * 60_000L)
                    })
                }
            }
        }
        // Listen took the favorite star's place (favorites are still a long-press on any channel).
        paintMiniListen()
        binding.btnMiniListen?.apply {
            visibility = View.VISIBLE
            setOnClickListener {
                if (miniListening) stopMiniListening(resumeVideo = true) else startMiniListening()
            }
        }

        val row = binding.miniLaterRow ?: return
        val chips = binding.miniLaterChips ?: return
        // Only with room to spare: on a short screen the extra row would push the channel list off it.
        if (resources.configuration.screenHeightDp < 600) { row.visibility = View.GONE; return }
        // The next one is already said above them on a phone in Cinematic, where a small screen has no room for more.
        val upcoming = viewModel.getUpcomingPrograms(streamId).let { if (phone != null && resources.configuration.screenHeightDp < 920) emptyList() else it }
        if (!stillPlaying()) return
        chips.removeAllViews()
        row.visibility = if (upcoming.isEmpty()) View.GONE else View.VISIBLE
        val d = resources.displayMetrics.density
        upcoming.forEach { p ->
            val start = ms(p.startTimestamp)
            val stop = ms(p.stopTimestamp)
            val set = ChannelTimerScheduler.isScheduled(this, streamId, start)
            chips.addView(android.widget.TextView(this).apply {
                text = "${time.format(java.util.Date(start))} · ${p.title}"
                textSize = 12f
                maxLines = 1
                maxWidth = (200 * d).toInt()
                ellipsize = android.text.TextUtils.TruncateAt.END
                setTextColor(getColor(if (set) R.color.rack_text else R.color.rack_text_secondary))
                setBackgroundResource(R.drawable.home_chip_bg)
                gravity = android.view.Gravity.CENTER_VERTICAL
                setPadding((10 * d).toInt(), 0, (10 * d).toInt(), 0)
                isFocusable = true
                if (set) {
                    val bell = androidx.core.content.ContextCompat.getDrawable(this@HomeActivity, R.drawable.ic_guide_bell)
                    bell?.setBounds(0, 0, (14 * d).toInt(), (14 * d).toInt())
                    setCompoundDrawablesRelative(null, null, bell, null)
                    compoundDrawablePadding = (6 * d).toInt()
                }
                layoutParams = android.widget.LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, (28 * d).toInt()).apply {
                    marginEnd = (6 * d).toInt()
                }
                // Tap sets or cancels the reminder; long-press offers Remind / Record.
                setOnClickListener {
                    // Read now, not from bind time: a long-press may have set it since.
                    if (ChannelTimerScheduler.isScheduled(this@HomeActivity, streamId, start)) {
                        ChannelTimerScheduler.cancel(this@HomeActivity, streamId)
                        Toast.makeText(this@HomeActivity, "Reminder cancelled", Toast.LENGTH_SHORT).show()
                    } else {
                        ChannelTimerScheduler.schedule(this@HomeActivity, streamId, channel.name, p.title, start)
                        Toast.makeText(this@HomeActivity, "Reminder set for ${p.title}", Toast.LENGTH_SHORT).show()
                    }
                    lifecycleScope.launch { refreshMiniExtras(streamId) }
                }
                setOnLongClickListener {
                    showReminderOrRecordChoice(channel, p.title, start, (stop - start).coerceAtLeast(60_000L), time.format(java.util.Date(start))) {
                        lifecycleScope.launch { refreshMiniExtras(streamId) }
                    }
                    true
                }
            })
        }
    }

    private fun startEpgRefreshLoop(streamId: Int) {
        epgRefreshJob?.cancel()
        epgRefreshJob = lifecycleScope.launch {
            while (true) {
                delay(60_000)
                if (currentMiniStreamId == streamId) refreshMiniEpg(streamId)
                else break
            }
        }
    }

    /** refreshMiniEpg's twin for a channel from a secondary provider (playMergedChannel), which
     * has no primary streamId to look the guide up by. Clears the strip when there's no guide. */
    private suspend fun refreshMergedMiniEpg(serverIndex: Int, streamId: Int) {
        phone?.refreshAiring()
        if (phone != null) return
        val epg = viewModel.getMergedMiniEpg(serverIndex, streamId)
        if (currentMiniServerIndex != serverIndex || currentMiniMergedStreamId != streamId) return
        binding.tvMiniEpg.text = epg?.text ?: ""
        val desc = epg?.description.orEmpty()
        binding.tvHeroDescription?.text = desc
        binding.tvHeroDescription?.visibility = if (desc.isNotBlank()) View.VISIBLE else View.GONE
        val progress = epg?.progress ?: 0
        binding.miniEpgProgress?.progress = progress
        binding.miniEpgProgress?.visibility = if (progress > 0) View.VISIBLE else View.GONE
        val minutesLeft = epg?.minutesLeft
        binding.tvMiniTimeLeft?.text = minutesLeft?.let {
            if (it >= 60) "${it / 60} h ${it % 60} min" else "$it min"
        }
        binding.miniTimeLeftCell?.visibility = if (minutesLeft != null) View.VISIBLE else View.GONE
    }

    private fun startMergedEpgRefreshLoop(serverIndex: Int, streamId: Int) {
        epgRefreshJob?.cancel()
        epgRefreshJob = lifecycleScope.launch {
            refreshMergedMiniEpg(serverIndex, streamId)
            while (true) {
                delay(60_000)
                if (currentMiniStreamId == -1 && currentMiniServerIndex == serverIndex &&
                    currentMiniMergedStreamId == streamId) refreshMergedMiniEpg(serverIndex, streamId)
                else break
            }
        }
    }

    private fun showVodSortDialog() {
        val options = listOf(
            HomeViewModel.VodSort.DEFAULT to "Default",
            HomeViewModel.VodSort.RATING_DESC to "Rating (High to Low)",
            HomeViewModel.VodSort.YEAR_NEWEST to "Year (Newest First)",
            HomeViewModel.VodSort.YEAR_OLDEST to "Year (Oldest First)",
            HomeViewModel.VodSort.RECENTLY_ADDED to "Recently Added"
        )
        val labels = options.map { it.second }.toTypedArray()
        val current = options.indexOfFirst { it.first == viewModel.vodSort.value }.coerceAtLeast(0)
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("Sort Movies")
            .setSingleChoiceItems(labels, current) { dialog, which ->
                viewModel.setVodSort(options[which].first)
                dialog.dismiss()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showMergedVodSortDialog() {
        val options = listOf(
            HomeViewModel.VodSort.DEFAULT to "Default",
            HomeViewModel.VodSort.RATING_DESC to "Rating (High to Low)",
            HomeViewModel.VodSort.YEAR_NEWEST to "Year (Newest First)",
            HomeViewModel.VodSort.YEAR_OLDEST to "Year (Oldest First)",
            HomeViewModel.VodSort.RECENTLY_ADDED to "Recently Added"
        )
        val labels = options.map { it.second }.toTypedArray()
        val current = options.indexOfFirst { it.first == viewModel.mergedVodSort.value }.coerceAtLeast(0)
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("Sort Movies")
            .setSingleChoiceItems(labels, current) { dialog, which ->
                viewModel.setMergedVodSort(options[which].first)
                dialog.dismiss()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showSeriesSortDialog() {
        val options = listOf(
            HomeViewModel.SeriesSort.DEFAULT to "Default",
            HomeViewModel.SeriesSort.RATING_DESC to "Rating (High to Low)",
            HomeViewModel.SeriesSort.YEAR_NEWEST to "Year (Newest First)",
            HomeViewModel.SeriesSort.YEAR_OLDEST to "Year (Oldest First)",
            HomeViewModel.SeriesSort.RECENTLY_ADDED to "Recently Added"
        )
        val labels = options.map { it.second }.toTypedArray()
        val current = options.indexOfFirst { it.first == viewModel.seriesSort.value }.coerceAtLeast(0)
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("Sort Series")
            .setSingleChoiceItems(labels, current) { dialog, which ->
                viewModel.setSeriesSort(options[which].first)
                dialog.dismiss()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun setupMenu() {
        binding.root.findViewById<android.widget.ImageButton?>(R.id.btnGenreFilterCollapse)?.setOnClickListener {
            genreFilterColumnCollapsed = !genreFilterColumnCollapsed
            applyGenreFilterColumnCollapsedState()
        }
        binding.swipeRefreshChannels?.setOnRefreshListener {
            if (binding.tabLayout.selectedTabPosition != TAB_FAVORITES) {
                binding.swipeRefreshChannels?.isRefreshing = false
            } else {
                viewModel.refreshNow()
                lifecycleScope.launch {
                    viewModel.loading.first { !it }
                    refreshFavoritesEpg()
                    binding.swipeRefreshChannels?.isRefreshing = false
                }
            }
        }
        binding.btnWhatsOnRow?.setOnClickListener { showWhatsOnNow() }
        binding.btnWhatsOnRow?.setOnLongClickListener { showUpNextTicker(); true }
        binding.btnRefresh?.setOnClickListener {
            viewModel.refreshNow()
            Toast.makeText(this, "Refreshing channels…", Toast.LENGTH_SHORT).show()
        }
        // Same connection check Settings > Provider Speed Test already runs (which includes the
        // primary at serverIndex -1 alongside every extra provider) — this is a quick-access
        // shortcut to just the primary's own result, requested since Providers tab's server list
        // structurally only ever holds extra providers (merged_channels table), not primary.
        binding.btnRefresh?.setOnLongClickListener {
            lifecycleScope.launch { showPrimaryProviderSpeedTest() }
            true
        }
        binding.btnRefreshProviders?.setOnClickListener {
            when (providersMode) {
                ProvidersMode.MOVIES -> {
                    viewModel.refreshMergedVod()
                    Toast.makeText(this, "Refreshing all providers' movies…", Toast.LENGTH_SHORT).show()
                }
                ProvidersMode.SERIES -> {
                    viewModel.refreshMergedSeries()
                    Toast.makeText(this, "Refreshing all providers' series…", Toast.LENGTH_SHORT).show()
                }
                ProvidersMode.LIVE -> {
                    viewModel.refreshMergedChannels()
                    Toast.makeText(this, "Refreshing all providers…", Toast.LENGTH_SHORT).show()
                }
            }
        }
        binding.btnProvidersVodSort?.setOnClickListener { showMergedVodSortDialog() }
        // Providers tab has three independent browse modes (see ProvidersMode kdoc), selected
        // directly via three side-by-side buttons (providersModeRow) rather than one cycling
        // toggle — switching always resets to that mode's top level, same as re-entering the
        // tab fresh.
        binding.btnProvidersModeLive?.setOnClickListener {
            providersMode = ProvidersMode.LIVE
            setProvidersModeButtonHighlight()
            showAllProvidersFromTop()
        }
        binding.btnProvidersModeMovies?.setOnClickListener {
            providersMode = ProvidersMode.MOVIES
            setProvidersModeButtonHighlight()
            viewModel.startObservingMergedVodServers()
            showAllProvidersMoviesFromTop()
        }
        binding.btnProvidersModeSeries?.setOnClickListener {
            providersMode = ProvidersMode.SERIES
            setProvidersModeButtonHighlight()
            viewModel.startObservingMergedSeriesServers()
            showAllProvidersSeriesFromTop()
        }
        setProvidersModeButtonHighlight()
        binding.btnVodSort?.setOnClickListener {
            if (binding.tabLayout.selectedTabPosition == TAB_SERIES) showSeriesSortDialog() else showVodSortDialog()
        }
        binding.btnSort?.setOnClickListener {
            viewModel.cycleSort()
            val label = when (viewModel.channelSort.value) {
                HomeViewModel.ChannelSort.DEFAULT -> "⇅ Default"
                HomeViewModel.ChannelSort.NAME_AZ -> "⇅ A-Z"
                HomeViewModel.ChannelSort.MOST_WATCHED -> "⇅ Popular"
                HomeViewModel.ChannelSort.RECENTLY_WATCHED -> "⇅ Recent"
                HomeViewModel.ChannelSort.MOST_RELIABLE -> "⇅ Reliable"
            }
            binding.btnSort?.text = label
            Toast.makeText(this, "Sort: ${label.drop(2).trim()}", Toast.LENGTH_SHORT).show()
        }
        binding.btnMenu.setOnClickListener {
            // One Settings screen everywhere since v6.87 — the Shield's own TvSettingsActivity is gone.
            settingsLauncher.launch(Intent(this, SettingsActivity::class.java))
        }
        binding.btnMultiView?.setOnClickListener {
            startActivity(Intent(this, com.iptvapp.ui.mosaic.MosaicActivity::class.java)
                .putExtra(com.iptvapp.ui.mosaic.MosaicActivity.EXTRA_STANDARD_LAYOUT, true))
        }
        binding.btnPhoneRemote?.setOnClickListener {
            startActivity(Intent(this, com.iptvapp.ui.remote.RemoteActivity::class.java))
        }
        binding.btnSearchAllProviders?.setOnClickListener { openSearch() }
        binding.btnSearchAllProvidersLand?.setOnClickListener { openSearch() }
        // The Concierge hands a channel or replay back like Search (timelineLauncher).
        binding.btnConcierge?.setOnClickListener { timelineLauncher.launch(com.iptvapp.ui.concierge.ConciergeActivity.intent(this)) }
        binding.btnConciergeLand?.setOnClickListener { timelineLauncher.launch(com.iptvapp.ui.concierge.ConciergeActivity.intent(this)) }
        binding.btnCollapsePip?.setOnClickListener { togglePipMode() }
        liveChannelAdapter.airProgressFor = viewModel::airProgress
        combinedFavoriteAdapter.airProgressFor = viewModel::airProgress
        mergedChannelAdapter.airProgressFor = viewModel::airProgress
        binding.root.findViewById<android.widget.TextView?>(R.id.btnPipRestore)
            ?.setOnClickListener { togglePipMode() }
        setupPipCornerDragResize()
    }

    private var pipCornerWidthPx = 0
    private var pipCornerHeightPx = 0

    /** The floating PiP corner box: tap restores the inline mini player, drag moves it
     * anywhere on screen, and pinch resizes it — like any other floating video window. */
    private fun setupPipCornerDragResize() {
        val pip = binding.pipCorner ?: return
        val density = resources.displayMetrics.density
        val minW = (140 * density).toInt()
        val minH = (80 * density).toInt()
        val maxW = (420 * density).toInt()
        val maxH = (260 * density).toInt()

        val gestureDetector = android.view.GestureDetector(this, object : android.view.GestureDetector.SimpleOnGestureListener() {
            override fun onSingleTapConfirmed(e: android.view.MotionEvent): Boolean {
                togglePipMode()
                return true
            }
        })
        val scaleDetector = android.view.ScaleGestureDetector(this, object : android.view.ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: android.view.ScaleGestureDetector): Boolean {
                if (pipCornerWidthPx == 0) {
                    pipCornerWidthPx = pip.layoutParams.width.takeIf { it > 0 } ?: (220 * density).toInt()
                    pipCornerHeightPx = pip.layoutParams.height.takeIf { it > 0 } ?: (130 * density).toInt()
                }
                pipCornerWidthPx = (pipCornerWidthPx * detector.scaleFactor).toInt().coerceIn(minW, maxW)
                pipCornerHeightPx = (pipCornerHeightPx * detector.scaleFactor).toInt().coerceIn(minH, maxH)
                pip.layoutParams = pip.layoutParams.apply {
                    width = pipCornerWidthPx
                    height = pipCornerHeightPx
                }
                return true
            }
        })

        var downRawX = 0f; var downRawY = 0f
        var startTranslationX = 0f; var startTranslationY = 0f
        pip.setOnTouchListener { view, event ->
            scaleDetector.onTouchEvent(event)
            gestureDetector.onTouchEvent(event)
            when (event.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX; downRawY = event.rawY
                    startTranslationX = view.translationX; startTranslationY = view.translationY
                }
                android.view.MotionEvent.ACTION_MOVE -> {
                    if (!scaleDetector.isInProgress) {
                        view.translationX = startTranslationX + (event.rawX - downRawX)
                        view.translationY = startTranslationY + (event.rawY - downRawY)
                    }
                }
            }
            true
        }
    }

    private fun togglePipMode() {
        if (isPipMode) {
            binding.pipCornerView?.player = null
            binding.miniPlayerView?.player = miniPlayer
            binding.miniPlayerContainer?.visibility = View.VISIBLE
            binding.miniInfoStrip?.visibility = View.VISIBLE
            binding.miniPlayerColumn?.visibility = View.VISIBLE
            binding.pipCorner?.visibility = View.GONE
            binding.btnCollapsePip?.text = "PiP ▼"
            isPipMode = false
        } else {
            binding.miniPlayerView?.player = null
            binding.pipCornerView?.player = miniPlayer
            binding.miniPlayerContainer?.visibility = View.GONE
            binding.miniInfoStrip?.visibility = View.GONE
            binding.miniPlayerColumn?.visibility = View.GONE // car box: let the channel panel take the row
            binding.pipCorner?.visibility = View.VISIBLE
            binding.tvPipChannelName?.text = currentMiniTitle
            isPipMode = true
        }
    }

    private fun setupRecyclerViews() {
        categoryAdapter = CategoryAdapter(
            onCategoryClick = onCategoryClick@{ category ->
                if (categoryBulkSelectMode &&
                    category.categoryId != SHOW_HIDDEN_CATEGORIES_SENTINEL &&
                    category.categoryId !in hiddenMergedVodCategoryKeys &&
                    category.categoryId !in hiddenMergedSeriesCategoryKeys) {
                    // Bulk-hide mode active — a plain tap toggles the checkbox instead of
                    // drilling into the category, same shape as ChannelAdapter's bulk-select.
                    if (!bulkSelectedCategoryIds.add(category.categoryId)) bulkSelectedCategoryIds.remove(category.categoryId)
                    categoryAdapter.submitBulkSelection(bulkSelectedCategoryIds.toSet())
                    Toast.makeText(this, "${bulkSelectedCategoryIds.size} selected", Toast.LENGTH_SHORT).show()
                    bulkSelectHandler.removeCallbacks(bulkSelectCategoryIdleRunnable)
                    if (bulkSelectedCategoryIds.isEmpty()) categoryBulkSelectMode = false
                    else bulkSelectHandler.postDelayed(bulkSelectCategoryIdleRunnable, 8000)
                    return@onCategoryClick
                }
                if (binding.tabLayout.selectedTabPosition == TAB_PROVIDERS && providersMode == ProvidersMode.MOVIES) {
                    // Movies-mode equivalent of the Live-mode 3-level drill just below —
                    // same server -> category -> items shape, mergedVodAdapter as the leaf list.
                    if (viewModel.selectedMergedVodServerIndex == null && category.categoryId == FAVORITES_SERVER_SENTINEL) {
                        // Aggregate "★ Favorites" — no category level, straight to the flat
                        // cross-provider favorites list.
                        viewModel.selectMergedVodAllFavoritesAcrossServers()
                        landscapeShowChannelsMode()
                        binding.rvCategories.visibility = View.GONE
                        binding.rvChannels.adapter = mergedVodAdapter
                    } else if (viewModel.selectedMergedVodServerIndex == null) {
                        viewModel.selectMergedVodServer(category.categoryId.toInt())
                        categoryAdapter.submitList(emptyList())
                        followFolders(viewModel.mergedVodCategories, ProvidersMode.MOVIES, { viewModel.selectedMergedVodServerIndex != null }, ::mergedVodCategoriesToSynthetic)
                    } else if (category.categoryId == SHOW_HIDDEN_CATEGORIES_SENTINEL) {
                        // Toggle reveal — re-render the same (already-fetched) category list
                        // with hidden rows included/excluded, no new fetch needed.
                        showingHiddenVodCategories = !showingHiddenVodCategories
                        categoryAdapter.submitList(mergedVodCategoriesToSynthetic(viewModel.mergedVodCategories.value))
                    } else if (category.categoryId in hiddenMergedVodCategoryKeys) {
                        // Tapping a revealed hidden row unhides it directly, rather than
                        // drilling into it like a normal category tap would.
                        viewModel.unhideMergedVodCategory(category.categoryId)
                        Toast.makeText(this, "Category unhidden", Toast.LENGTH_SHORT).show()
                    } else {
                        val rawCategoryId = category.categoryId.substringAfter(':', category.categoryId)
                        val categoryId = if (rawCategoryId == NO_CATEGORY_ID) null else rawCategoryId
                        viewModel.selectMergedVodCategory(categoryId)
                        landscapeShowChannelsMode()
                        binding.rvChannels.adapter = mergedVodAdapter
                    }
                } else if (binding.tabLayout.selectedTabPosition == TAB_PROVIDERS && providersMode == ProvidersMode.SERIES) {
                    // Series-mode equivalent — same server -> category -> items drill, but the
                    // leaf list opens SeriesDetailActivity per tap instead of playing directly
                    // (see mergedSeriesAdapter's onItemClick wiring), since a series item isn't
                    // itself a single playable stream.
                    if (viewModel.selectedMergedSeriesServerIndex == null && category.categoryId == FAVORITES_SERVER_SENTINEL) {
                        viewModel.selectMergedSeriesAllFavoritesAcrossServers()
                        landscapeShowChannelsMode()
                        binding.rvCategories.visibility = View.GONE
                        binding.rvChannels.adapter = mergedSeriesAdapter
                    } else if (viewModel.selectedMergedSeriesServerIndex == null) {
                        viewModel.selectMergedSeriesServer(category.categoryId.toInt())
                        categoryAdapter.submitList(emptyList())
                        followFolders(viewModel.mergedSeriesCategories, ProvidersMode.SERIES, { viewModel.selectedMergedSeriesServerIndex != null }, ::mergedSeriesCategoriesToSynthetic)
                    } else if (category.categoryId == SHOW_HIDDEN_CATEGORIES_SENTINEL) {
                        showingHiddenSeriesCategories = !showingHiddenSeriesCategories
                        categoryAdapter.submitList(mergedSeriesCategoriesToSynthetic(viewModel.mergedSeriesCategories.value))
                    } else if (category.categoryId in hiddenMergedSeriesCategoryKeys) {
                        viewModel.unhideMergedSeriesCategory(category.categoryId)
                        Toast.makeText(this, "Category unhidden", Toast.LENGTH_SHORT).show()
                    } else {
                        val rawCategoryId = category.categoryId.substringAfter(':', category.categoryId)
                        val categoryId = if (rawCategoryId == NO_CATEGORY_ID) null else rawCategoryId
                        viewModel.selectMergedSeriesCategory(categoryId)
                        landscapeShowChannelsMode()
                        binding.rvChannels.adapter = mergedSeriesAdapter
                    }
                } else if (binding.tabLayout.selectedTabPosition == TAB_PROVIDERS) {
                    // 3-level drill (server -> category -> channels): the first tap picks a
                    // server and should show ITS categories next, not jump to channels yet.
                    // A "★ Favorites" entry above the real provider list aggregates that mode's
                    // favorites across every configured secondary provider at once — no category
                    // level, straight to the flat list, same shape as the other two modes above.
                    if (viewModel.selectedMergedServerIndex == null && category.categoryId == FAVORITES_SERVER_SENTINEL) {
                        viewModel.selectMergedAllFavoritesAcrossServers()
                        landscapeShowChannelsMode()
                        binding.rvCategories.visibility = View.GONE
                        binding.rvChannels.adapter = mergedChannelAdapter
                    } else if (viewModel.selectedMergedServerIndex == null) {
                        viewModel.selectMergedServer(category.categoryId.toInt())
                        categoryAdapter.submitList(emptyList())
                        followFolders(viewModel.mergedCategories, ProvidersMode.LIVE, { viewModel.selectedMergedServerIndex != null }, ::mergedCategoriesToSynthetic)
                    } else {
                        // category.categoryId here is the scoped "serverIndex:categoryId" key
                        // mergedCategoriesToSynthetic builds (so the shared star-favorite check
                        // works without collisions across servers) — strip the prefix back off
                        // to get the real category id selectMergedCategory expects.
                        val rawCategoryId = category.categoryId.substringAfter(':', category.categoryId)
                        val categoryId = if (rawCategoryId == NO_CATEGORY_ID) null else rawCategoryId
                        viewModel.selectMergedCategory(categoryId)
                        landscapeShowChannelsMode()
                        binding.rvChannels.adapter = mergedChannelAdapter
                    }
                } else {
                    // Live and Categories now use liveCategoryAdapter/LiveCategoryRow (see
                    // setupRecyclerViews' construction of that adapter) — only Movies still
                    // routes a plain CategoryEntity click through here.
                    when (binding.tabLayout.selectedTabPosition) {
                        TAB_MOVIES -> {
                            if (category.categoryId == VOD_FAVORITES_SENTINEL) viewModel.selectVodFavorites()
                            else if (category.categoryId == VOD_WATCHED_SENTINEL) viewModel.selectVodWatched()
                            else if (category.categoryId == VOD_BECAUSE_YOU_WATCHED_SENTINEL) viewModel.selectVodBecauseYouWatched()
                            else viewModel.selectVodCategory(category.categoryId)
                        }
                    }
                    landscapeShowChannelsMode()
                }
            },
            onCategoryLongClick = { category ->
                // Category-favoriting/pinning is a LIVE-only concept (matches primary Movies/
                // Series, which have no category-level favorite at all) — this handler used to
                // fire for Movies/Series categories too whenever a merged server was selected,
                // incorrectly toggling a "category favorite" that Movies/Series don't have a
                // concept of, against a Movies/Series category id string it wasn't meant to see.
                if (binding.tabLayout.selectedTabPosition == TAB_PROVIDERS &&
                    providersMode == ProvidersMode.LIVE && viewModel.selectedMergedServerIndex != null) {
                    // Only meaningful one level in (after a server is picked) — at the
                    // server-picker level category.categoryId actually holds the serverIndex
                    // string (see onCategoryClick above), not a real category id.
                    viewModel.toggleMergedCategoryFavorite(category.categoryId)
                    Toast.makeText(this, "Category favorite updated", Toast.LENGTH_SHORT).show()
                } else if (binding.tabLayout.selectedTabPosition == TAB_PROVIDERS &&
                    providersMode == ProvidersMode.MOVIES && viewModel.selectedMergedVodServerIndex != null &&
                    category.categoryId != SHOW_HIDDEN_CATEGORIES_SENTINEL) {
                    showCategoryBulkHideDialog(category, isSeries = false)
                } else if (binding.tabLayout.selectedTabPosition == TAB_PROVIDERS &&
                    providersMode == ProvidersMode.SERIES && viewModel.selectedMergedSeriesServerIndex != null &&
                    category.categoryId != SHOW_HIDDEN_CATEGORIES_SENTINEL) {
                    showSeriesCategoryLongPressMenu(category)
                }
            }
        )

        channelAdapter = ChannelAdapter(
            onChannelClick = { channel ->
                if (bulkSelectMode) {
                    if (!bulkSelectedIds.add(channel.streamId)) bulkSelectedIds.remove(channel.streamId)
                    channelAdapter.submitBulkSelection(bulkSelectedIds.toSet())
                    updateBulkSelectUi()
                    Toast.makeText(this, "${bulkSelectedIds.size} selected", Toast.LENGTH_SHORT).show()
                    bulkSelectHandler.removeCallbacks(bulkSelectIdleRunnable)
                    if (bulkSelectedIds.isEmpty()) bulkSelectMode = false
                    else bulkSelectHandler.postDelayed(bulkSelectIdleRunnable, 8000)
                } else {
                    lifecycleScope.launch {
                        playInMiniPlayer(channel)
                        viewModel.markChannelWatched(channel.streamId)
                        viewModel.setCurrentlyPlaying(channel.streamId)
                    }
                    scheduleContentAutoCollapse()
                }
            },
            onChannelDoubleClick = { channel ->
                val currentIds = viewModel.channels.value.map { it.streamId }.toIntArray()
                lifecycleScope.launch {
                    val ch = reliableCopyOrSelf(channel)
                    val url = viewModel.getLiveStreamUrl(ch.streamId)
                    openPlayer(url, ch.name, ch.streamId, currentIds, zapFromStreamId = channel.streamId)
                }
            },
            onFavoriteClick = { channel ->
                viewModel.toggleChannelFavorite(channel.streamId)
                val msg = if (channel.isFavorite) "Removed from favorites" else "Added to favorites"
                Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
            },
            onChannelLongClick = { channel -> showChannelActionsMenu(channel) },
            // Opt-in only (default off) — see PreferencesManager.liveChannelPreviewEnabled's
            // kdoc for why. getLiveChannelPreviewUrl itself re-checks the setting before
            // resolving a URL, so this stays correct even if the toggle changes mid-session
            // without needing to rebuild the adapter.
            livePreviewUrlProvider = { channel -> viewModel.getLiveChannelPreviewUrl(channel) }
        )
        // "+N" only for the exact category list it was counted for (Combine duplicate channels).
        channelAdapter.duplicateCountsFor = viewModel::duplicateCountsFor
        lifecycleScope.launch { viewModel.duplicateCountsChanged.collect { channelAdapter.refreshDuplicateCopies() } }

        mergedChannelAdapter = MergedChannelAdapter(
            onChannelClick = { channel ->
                if (bulkSelectMergedMode) {
                    val key = "${channel.serverIndex}:${channel.streamId}"
                    if (!bulkSelectedMergedKeys.add(key)) bulkSelectedMergedKeys.remove(key)
                    mergedChannelAdapter.submitBulkSelection(bulkSelectedMergedKeys.toSet())
                    updateBulkSelectUi()
                    Toast.makeText(this, "${bulkSelectedMergedKeys.size} selected", Toast.LENGTH_SHORT).show()
                    bulkSelectHandler.removeCallbacks(bulkSelectMergedIdleRunnable)
                    if (bulkSelectedMergedKeys.isEmpty()) bulkSelectMergedMode = false
                    else bulkSelectHandler.postDelayed(bulkSelectMergedIdleRunnable, 8000)
                } else {
                    playMergedChannel(channel)
                }
            },
            onFavoriteClick = { channel ->
                viewModel.setMergedChannelFavorite(channel, !channel.isFavorite)
                Toast.makeText(this, if (channel.isFavorite) "Removed from favorites" else "Added to favorites", Toast.LENGTH_SHORT).show()
            },
            onChannelLongClick = { channel -> showMergedChannelActionsMenu(channel) },
            onChannelDoubleClick = { channel ->
                lifecycleScope.launch {
                    try {
                        val url = viewModel.getMergedLiveStreamUrl(channel.serverIndex, channel.streamId)
                        openPlayer(url, "${channel.name} · ${channel.serverNickname}", -1, serverIndex = channel.serverIndex, mergedStreamId = channel.streamId)
                    } catch (_: Exception) {
                        Toast.makeText(this@HomeActivity, "Couldn't load this channel", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        )
        // "+N" only for the exact category list it was counted for (Combine duplicate channels).
        mergedChannelAdapter.duplicateCountsFor = viewModel::duplicateCountsFor
        lifecycleScope.launch { viewModel.duplicateCountsChanged.collect { mergedChannelAdapter.refreshDuplicateCopies() } }

        mergedVodAdapter = MergedVodAdapter(
            onItemClick = onItemClick@{ vod ->
                if (bulkSelectMergedVodMode) {
                    val key = "${vod.serverIndex}:${vod.streamId}"
                    if (!bulkSelectedMergedVodKeys.add(key)) bulkSelectedMergedVodKeys.remove(key)
                    mergedVodAdapter.submitBulkSelection(bulkSelectedMergedVodKeys.toSet())
                    updateBulkSelectUi()
                    Toast.makeText(this, "${bulkSelectedMergedVodKeys.size} selected", Toast.LENGTH_SHORT).show()
                    bulkSelectHandler.removeCallbacks(bulkSelectMergedVodIdleRunnable)
                    if (bulkSelectedMergedVodKeys.isEmpty()) bulkSelectMergedVodMode = false
                    else bulkSelectHandler.postDelayed(bulkSelectMergedVodIdleRunnable, 8000)
                    return@onItemClick
                }
                startActivity(Intent(this, com.iptvapp.ui.vod.MergedVodDetailActivity::class.java).apply {
                    putExtra("server_index", vod.serverIndex)
                    putExtra("vod_stream_id", vod.streamId)
                    putExtra("vod_name", vod.name)
                    putExtra("vod_container_extension", vod.containerExtension)
                    putExtra("vod_cover", vod.streamIcon)
                    putExtra("vod_rating", vod.rating)
                    putExtra("vod_is_favorite", vod.isFavorite)
                    putExtra("server_nickname", vod.serverNickname)
                })
            },
            onFavoriteClick = { vod ->
                viewModel.setMergedVodFavorite(vod, !vod.isFavorite)
                Toast.makeText(this, if (vod.isFavorite) "Removed from favorites" else "Added to favorites", Toast.LENGTH_SHORT).show()
            },
            onItemLongClick = onItemLongClick@{ vod ->
                if (bulkSelectMergedVodMode) {
                    // A second long-press mid-selection means "I want to act on the whole set",
                    // not "toggle this one more item" (that's what plain taps already do) —
                    // offers Select All (every currently-loaded row, not just this category),
                    // Deselect All, or just close without changing anything.
                    showBulkSelectAllMenu(
                        itemLabel = "movies",
                        onSelectAll = {
                            bulkSelectedMergedVodKeys.addAll(viewModel.mergedVod.value.map { "${it.serverIndex}:${it.streamId}" })
                            mergedVodAdapter.submitBulkSelection(bulkSelectedMergedVodKeys.toSet())
                            updateBulkSelectUi()
                            Toast.makeText(this, "${bulkSelectedMergedVodKeys.size} selected", Toast.LENGTH_SHORT).show()
                            bulkSelectHandler.removeCallbacks(bulkSelectMergedVodIdleRunnable)
                            bulkSelectHandler.postDelayed(bulkSelectMergedVodIdleRunnable, 8000)
                        },
                        onDeselectAll = { clearBulkSelectionMergedVod() }
                    )
                    return@onItemLongClick
                }
                bulkSelectMergedVodMode = true
                val key = "${vod.serverIndex}:${vod.streamId}"
                bulkSelectedMergedVodKeys.add(key)
                mergedVodAdapter.submitBulkSelection(bulkSelectedMergedVodKeys.toSet())
                updateBulkSelectUi()
                Toast.makeText(this, "${bulkSelectedMergedVodKeys.size} selected — tap more movies to hide", Toast.LENGTH_SHORT).show()
                bulkSelectHandler.removeCallbacks(bulkSelectMergedVodIdleRunnable)
                bulkSelectHandler.postDelayed(bulkSelectMergedVodIdleRunnable, 8000)
            },
            vodPreviewUrlProvider = { vod -> viewModel.getMergedVodPreviewUrl(vod) }
        )

        mergedSeriesAdapter = MergedSeriesAdapter(
            onItemClick = onItemClick@{ series ->
                if (bulkSelectMergedSeriesMode) {
                    val key = "${series.serverIndex}:${series.seriesId}"
                    if (!bulkSelectedMergedSeriesKeys.add(key)) bulkSelectedMergedSeriesKeys.remove(key)
                    mergedSeriesAdapter.submitBulkSelection(bulkSelectedMergedSeriesKeys.toSet())
                    updateBulkSelectUi()
                    Toast.makeText(this, "${bulkSelectedMergedSeriesKeys.size} selected", Toast.LENGTH_SHORT).show()
                    bulkSelectHandler.removeCallbacks(bulkSelectMergedSeriesIdleRunnable)
                    if (bulkSelectedMergedSeriesKeys.isEmpty()) bulkSelectMergedSeriesMode = false
                    else bulkSelectHandler.postDelayed(bulkSelectMergedSeriesIdleRunnable, 8000)
                    return@onItemClick
                }
                startActivity(Intent(this, SeriesDetailActivity::class.java).apply {
                    putExtra("series_id", series.seriesId)
                    putExtra("series_name", series.name)
                    putExtra("series_cover", series.cover)
                    putExtra("series_genre", series.genre)
                    putExtra("series_rating", series.rating)
                    putExtra("series_plot", series.plot)
                    putExtra("server_index", series.serverIndex)
                })
            },
            onFavoriteClick = { series ->
                viewModel.setMergedSeriesFavorite(series, !series.isFavorite)
                Toast.makeText(this, if (series.isFavorite) "Removed from favorites" else "Added to favorites", Toast.LENGTH_SHORT).show()
            },
            onItemLongClick = onItemLongClick@{ series ->
                if (bulkSelectMergedSeriesMode) {
                    showBulkSelectAllMenu(
                        itemLabel = "shows",
                        onSelectAll = {
                            bulkSelectedMergedSeriesKeys.addAll(viewModel.mergedSeries.value.map { "${it.serverIndex}:${it.seriesId}" })
                            mergedSeriesAdapter.submitBulkSelection(bulkSelectedMergedSeriesKeys.toSet())
                            updateBulkSelectUi()
                            Toast.makeText(this, "${bulkSelectedMergedSeriesKeys.size} selected", Toast.LENGTH_SHORT).show()
                            bulkSelectHandler.removeCallbacks(bulkSelectMergedSeriesIdleRunnable)
                            bulkSelectHandler.postDelayed(bulkSelectMergedSeriesIdleRunnable, 8000)
                        },
                        onDeselectAll = { clearBulkSelectionMergedSeries() }
                    )
                    return@onItemLongClick
                }
                bulkSelectMergedSeriesMode = true
                val key = "${series.serverIndex}:${series.seriesId}"
                bulkSelectedMergedSeriesKeys.add(key)
                mergedSeriesAdapter.submitBulkSelection(bulkSelectedMergedSeriesKeys.toSet())
                updateBulkSelectUi()
                Toast.makeText(this, "${bulkSelectedMergedSeriesKeys.size} selected — tap more shows to hide", Toast.LENGTH_SHORT).show()
                bulkSelectHandler.removeCallbacks(bulkSelectMergedSeriesIdleRunnable)
                bulkSelectHandler.postDelayed(bulkSelectMergedSeriesIdleRunnable, 8000)
            }
        )

        combinedFavoriteAdapter = CombinedFavoriteAdapter(
            onChannelClick = onChannelClick@{ item ->
                if (bulkSelectFavoritesMode) {
                    if (!bulkSelectedFavoriteIds.add(item.id)) bulkSelectedFavoriteIds.remove(item.id)
                    combinedFavoriteAdapter.submitBulkSelection(bulkSelectedFavoriteIds.toSet())
                    updateBulkSelectUi()
                    Toast.makeText(this, "${bulkSelectedFavoriteIds.size} selected", Toast.LENGTH_SHORT).show()
                    bulkSelectHandler.removeCallbacks(bulkSelectFavoritesIdleRunnable)
                    if (bulkSelectedFavoriteIds.isEmpty()) bulkSelectFavoritesMode = false
                    else bulkSelectHandler.postDelayed(bulkSelectFavoritesIdleRunnable, 8000)
                    return@onChannelClick
                }
                currentMiniCombinedFavoriteId = item.id
                combinedFavoriteAdapter.setCurrentlyPlayingId(item.id)
                when (item) {
                    is CombinedFavorite.Primary -> {
                        lifecycleScope.launch {
                            playInMiniPlayer(item.channel)
                            viewModel.markChannelWatched(item.channel.streamId)
                            viewModel.setCurrentlyPlaying(item.channel.streamId)
                        }
                        scheduleContentAutoCollapse()
                    }
                    is CombinedFavorite.Merged -> playMergedChannel(item.channel)
                }
            },
            onChannelDoubleClick = { item ->
                when (item) {
                    is CombinedFavorite.Primary -> {
                        val currentIds = viewModel.combinedFavorites.value.mapNotNull { (it as? CombinedFavorite.Primary)?.channel?.streamId }.toIntArray()
                        lifecycleScope.launch {
                            val ch = reliableCopyOrSelf(item.channel)
                            val url = viewModel.getLiveStreamUrl(ch.streamId)
                            openPlayer(url, ch.name, ch.streamId, currentIds, zapFromStreamId = item.channel.streamId)
                        }
                    }
                    is CombinedFavorite.Merged -> {
                        lifecycleScope.launch {
                            try {
                                val url = viewModel.getMergedLiveStreamUrl(item.channel.serverIndex, item.channel.streamId)
                                openPlayer(
                                    url, "${item.channel.name} · ${item.channel.serverNickname}", -1,
                                    serverIndex = item.channel.serverIndex, mergedStreamId = item.channel.streamId
                                )
                            } catch (_: Exception) {
                                Toast.makeText(this@HomeActivity, "Couldn't load this channel", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                }
            },
            onFavoriteClick = { item ->
                viewModel.toggleCombinedFavorite(item)
                val wasFavorite = when (item) {
                    is CombinedFavorite.Primary -> item.channel.isFavorite
                    is CombinedFavorite.Merged -> item.channel.isFavorite
                }
                Toast.makeText(this, if (wasFavorite) "Removed from favorites" else "Added to favorites", Toast.LENGTH_SHORT).show()
            },
            onChannelLongClick = onChannelLongClick@{ item ->
                if (bulkSelectFavoritesMode) {
                    showBulkSelectAllMenu(
                        itemLabel = "channels",
                        onSelectAll = {
                            bulkSelectedFavoriteIds.addAll(combinedFavoriteAdapter.currentList.map { it.id })
                            combinedFavoriteAdapter.submitBulkSelection(bulkSelectedFavoriteIds.toSet())
                            updateBulkSelectUi()
                            Toast.makeText(this, "${bulkSelectedFavoriteIds.size} selected", Toast.LENGTH_SHORT).show()
                            bulkSelectHandler.removeCallbacks(bulkSelectFavoritesIdleRunnable)
                            bulkSelectHandler.postDelayed(bulkSelectFavoritesIdleRunnable, 8000)
                        },
                        onDeselectAll = { clearBulkSelectionFavorites() }
                    )
                    return@onChannelLongClick
                }
                showFavoriteActionsMenu(item)
            },
            livePreviewUrlProvider = { item ->
                when (item) {
                    is CombinedFavorite.Primary -> viewModel.getLiveChannelPreviewUrl(item.channel)
                    is CombinedFavorite.Merged -> viewModel.getMergedLiveChannelPreviewUrl(item.channel)
                }
            }
        )
        favoritesItemTouchHelper = ItemTouchHelper(FavoritesReorderCallback(combinedFavoriteAdapter))
        combinedFavoriteAdapter.itemTouchHelper = favoritesItemTouchHelper
        favoritesItemTouchHelper.attachToRecyclerView(binding.rvChannels)

        liveCategoryAdapter = LiveCategoryAdapter(
            onCategoryClick = { row ->
                viewModel.selectCombinedCategory(row)
                liveCategoryAdapter.setSelectedId(row.id)
                landscapeShowChannelsMode()
            },
            onCategoryLongClick = { row ->
                viewModel.toggleCombinedCategoryFavorite(row)
                Toast.makeText(this, "Category favorite updated", Toast.LENGTH_SHORT).show()
            }
        )

        liveChannelAdapter = LiveChannelAdapter(
            onChannelClick = onChannelClick@{ row ->
                if (bulkSelectLiveMode) {
                    if (!bulkSelectedLiveIds.add(row.id)) bulkSelectedLiveIds.remove(row.id)
                    liveChannelAdapter.submitBulkSelection(bulkSelectedLiveIds.toSet())
                    updateBulkSelectUi()
                    Toast.makeText(this, "${bulkSelectedLiveIds.size} selected", Toast.LENGTH_SHORT).show()
                    bulkSelectHandler.removeCallbacks(bulkSelectLiveIdleRunnable)
                    if (bulkSelectedLiveIds.isEmpty()) bulkSelectLiveMode = false
                    else bulkSelectHandler.postDelayed(bulkSelectLiveIdleRunnable, 8000)
                    return@onChannelClick
                }
                val ch = row.channel
                val merged = row.mergedChannel
                if (ch != null) {
                    currentMiniCombinedFavoriteId = row.id
                    lifecycleScope.launch {
                        playInMiniPlayer(ch)
                        viewModel.markChannelWatched(ch.streamId)
                        viewModel.setCurrentlyPlaying(ch.streamId)
                    }
                    scheduleContentAutoCollapse()
                } else if (merged != null) {
                    playMergedChannel(merged)
                }
            },
            onChannelDoubleClick = { row ->
                val ch = row.channel
                val merged = row.mergedChannel
                if (ch != null) {
                    val currentIds = viewModel.combinedLiveChannels.value.mapNotNull { it.channel?.streamId }.toIntArray()
                    lifecycleScope.launch {
                        val tuned = reliableCopyOrSelf(ch)
                        val url = viewModel.getLiveStreamUrl(tuned.streamId)
                        openPlayer(url, tuned.name, tuned.streamId, currentIds, zapFromStreamId = ch.streamId)
                    }
                } else if (merged != null) {
                    lifecycleScope.launch {
                        try {
                            val url = viewModel.getMergedLiveStreamUrl(merged.serverIndex, merged.streamId)
                            openPlayer(
                                url, "${merged.name} · ${merged.serverNickname}", -1,
                                serverIndex = merged.serverIndex, mergedStreamId = merged.streamId
                            )
                        } catch (_: Exception) {
                            Toast.makeText(this@HomeActivity, "Couldn't load this channel", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            },
            onFavoriteClick = { row ->
                viewModel.toggleLiveRowFavorite(row)
                Toast.makeText(this, if (row.isFavorite) "Removed from favorites" else "Added to favorites", Toast.LENGTH_SHORT).show()
            },
            onChannelLongClick = { row -> showLiveRowActionsMenu(row) },
            livePreviewUrlProvider = { row ->
                val ch = row.channel
                val merged = row.mergedChannel
                when {
                    ch != null -> viewModel.getLiveChannelPreviewUrl(ch)
                    merged != null -> viewModel.getMergedLiveChannelPreviewUrl(merged)
                    else -> null
                }
            }
        )
        // "+N" only for the exact category list it was counted for (Combine duplicate channels).
        liveChannelAdapter.duplicateCountsFor = viewModel::duplicateCountsFor
        lifecycleScope.launch { viewModel.duplicateCountsChanged.collect { liveChannelAdapter.refreshDuplicateCopies() } }

        vodAdapter = VodAdapter(
            onVodClick = { vod ->
                lifecycleScope.launch {
                    val url = viewModel.getVodStreamUrl(vod.streamId, vod.containerExtension)
                    val progress = viewModel.getVodProgress(vod.streamId)
                    currentMiniUrl = url
                    currentMiniTitle = vod.name
                    currentMiniStreamId = vod.streamId
                    currentMiniServerIndex = -1
                    currentMiniIsVod = true
                    miniPlayJob?.cancel()
                    freshMini()
                    binding.tvMiniChannelName.text = vod.name
                    miniPlayer?.let {
                        it.setMediaItem(androidx.media3.common.MediaItem.fromUri(url))
                        it.prepare()
                        it.playWhenReady = true
                    }
                    // Store VOD info for fullscreen button
                    binding.btnFullscreen?.setOnClickListener {
            if (currentMiniUrl.isNotEmpty()) {
                val currentPos = miniPlayer?.currentPosition ?: 0L
                openPlayer(
                    currentMiniUrl, currentMiniTitle, currentMiniStreamId, isVod = currentMiniIsVod, resumeMs = currentPos,
                    serverIndex = currentMiniServerIndex, mergedStreamId = currentMiniMergedStreamId
                )
            }
        }
                }
            },
            onFavoriteClick = { vod -> viewModel.toggleVodFavorite(vod) },
            onVodLongClick = { vod ->
                startActivity(Intent(this, com.iptvapp.ui.vod.VodDetailActivity::class.java).apply {
                    putExtra("vod_stream_id", vod.streamId)
                    putExtra("vod_name", vod.name)
                    putExtra("vod_container_extension", vod.containerExtension)
                    putExtra("vod_cover", vod.streamIcon)
                    putExtra("vod_rating", vod.rating)
                })
            },
            vodPreviewUrlProvider = { vod -> viewModel.getVodPreviewUrl(vod) }
        )

        seriesAdapter = SeriesAdapter(
            onSeriesClick = onSeriesClick@{ series ->
                if (bulkSelectSeriesMode) {
                    if (!bulkSelectedSeriesIds.add(series.seriesId)) bulkSelectedSeriesIds.remove(series.seriesId)
                    seriesAdapter.submitBulkSelection(bulkSelectedSeriesIds.toSet())
                    updateBulkSelectUi()
                    Toast.makeText(this, "${bulkSelectedSeriesIds.size} selected", Toast.LENGTH_SHORT).show()
                    bulkSelectHandler.removeCallbacks(bulkSelectSeriesIdleRunnable)
                    if (bulkSelectedSeriesIds.isEmpty()) bulkSelectSeriesMode = false
                    else bulkSelectHandler.postDelayed(bulkSelectSeriesIdleRunnable, 8000)
                    return@onSeriesClick
                }
                startActivity(Intent(this, SeriesDetailActivity::class.java).apply {
                    putExtra("series_id", series.seriesId)
                    putExtra("series_name", series.name)
                    putExtra("series_cover", series.cover)
                    putExtra("series_genre", series.genre)
                    putExtra("series_rating", series.rating)
                    putExtra("series_plot", series.plot)
                })
            },
            onFavoriteClick = { series -> viewModel.toggleSeriesFavorite(series) },
            onSeriesLongClick = onSeriesLongClick@{ series ->
                if (bulkSelectSeriesMode) {
                    showBulkSelectAllMenu(
                        itemLabel = "shows",
                        onSelectAll = {
                            bulkSelectedSeriesIds.addAll(viewModel.series.value.map { it.seriesId })
                            seriesAdapter.submitBulkSelection(bulkSelectedSeriesIds.toSet())
                            updateBulkSelectUi()
                            Toast.makeText(this, "${bulkSelectedSeriesIds.size} selected", Toast.LENGTH_SHORT).show()
                            bulkSelectHandler.removeCallbacks(bulkSelectSeriesIdleRunnable)
                            bulkSelectHandler.postDelayed(bulkSelectSeriesIdleRunnable, 8000)
                        },
                        onDeselectAll = { clearBulkSelectionSeries() }
                    )
                    return@onSeriesLongClick
                }
                bulkSelectSeriesMode = true
                bulkSelectedSeriesIds.add(series.seriesId)
                seriesAdapter.submitBulkSelection(bulkSelectedSeriesIds.toSet())
                updateBulkSelectUi()
                Toast.makeText(this, "${bulkSelectedSeriesIds.size} selected — tap more shows to hide", Toast.LENGTH_SHORT).show()
                bulkSelectHandler.removeCallbacks(bulkSelectSeriesIdleRunnable)
                bulkSelectHandler.postDelayed(bulkSelectSeriesIdleRunnable, 8000)
            }
        )

        // History tab — see WatchingAdapter kdoc for why this replaced the old channelAdapter/
        // vodAdapter mixup. Tapping resumes exactly like the equivalent long-press elsewhere.
        watchingAdapter = WatchingAdapter(
            onChannelClick = { channel ->
                if (phone != null) watchFull(channel, null) else lifecycleScope.launch {
                    playInMiniPlayer(channel)
                    viewModel.markChannelWatched(channel.streamId)
                    viewModel.setCurrentlyPlaying(channel.streamId)
                }
            },
            onChannelFavoriteClick = { channel -> viewModel.toggleChannelFavorite(channel.streamId) },
            onVodClick = { vod ->
                startActivity(Intent(this, com.iptvapp.ui.vod.VodDetailActivity::class.java).apply {
                    putExtra("vod_stream_id", vod.streamId)
                    putExtra("vod_name", vod.name)
                    putExtra("vod_container_extension", vod.containerExtension)
                    putExtra("vod_cover", vod.streamIcon)
                    putExtra("vod_rating", vod.rating)
                })
            },
            onVodFavoriteClick = { vod -> viewModel.toggleVodFavorite(vod) },
            onSeriesClick = { row ->
                val series = row.series
                startActivity(Intent(this, SeriesDetailActivity::class.java).apply {
                    putExtra("series_id", series.seriesId)
                    putExtra("series_name", series.name)
                    putExtra("series_cover", series.cover)
                    putExtra("series_genre", series.genre)
                    putExtra("series_rating", series.rating)
                    putExtra("series_plot", series.plot)
                })
            },
            onSeriesFavoriteClick = { row -> viewModel.toggleSeriesFavorite(row.series) },
            onBulkStart = { key ->
                bulkSelectWatchingMode = true
                bulkSelectedWatchingKeys.add(key)
                watchingAdapter.submitBulkSelection(bulkSelectedWatchingKeys.toSet())
                updateBulkSelectUi()
                Toast.makeText(this, "1 selected", Toast.LENGTH_SHORT).show()
                bulkSelectHandler.postDelayed(bulkSelectWatchingIdleRunnable, 8000)
            },
            onBulkToggle = { key ->
                if (!bulkSelectedWatchingKeys.add(key)) bulkSelectedWatchingKeys.remove(key)
                watchingAdapter.submitBulkSelection(bulkSelectedWatchingKeys.toSet())
                updateBulkSelectUi()
                Toast.makeText(this, "${bulkSelectedWatchingKeys.size} selected", Toast.LENGTH_SHORT).show()
                bulkSelectHandler.removeCallbacks(bulkSelectWatchingIdleRunnable)
                if (bulkSelectedWatchingKeys.isEmpty()) bulkSelectWatchingMode = false
                else bulkSelectHandler.postDelayed(bulkSelectWatchingIdleRunnable, 8000)
            }
        )

        guideAdapter = GuideAdapter(
            onChannelClick = { row ->
                val mergedCh = row.mergedChannel
                if (phone != null) {
                    watchFull(row.channel, mergedCh)
                } else if (mergedCh != null) {
                    // Merged/secondary-provider row — no DB-backed ChannelEntity to open a
                    // fullscreen player against directly, so this mirrors exactly what tapping
                    // a merged channel does everywhere else in the app (mini player first,
                    // fullscreen via the hero "Watch" button using playMergedChannel's own
                    // openPlayer wiring with serverIndex/mergedStreamId).
                    playMergedChannel(mergedCh)
                } else {
                    // Mini player only — was also immediately opening fullscreen right after,
                    // which meant the mini-player step was invisible in practice. Matches
                    // Favorites' What's On Now strip and every other list: tap plays in the mini
                    // player, a separate tap on the mini player itself goes fullscreen.
                    row.channel?.let { ch -> playInMiniPlayer(ch) }
                }
            },
            onReplayClick = { row, program ->
                // Replays on any provider with an archive (GuideAdapter shows the replay only when
                // row.canReplay): the main one by stream id, another by server index + its own id.
                lifecycleScope.launch {
                    val startSec = if (program.startTimestamp < 100000000000L)
                        program.startTimestamp
                    else
                        program.startTimestamp / 1000L
                    val stopSec = if (program.stopTimestamp < 100000000000L)
                        program.stopTimestamp
                    else
                        program.stopTimestamp / 1000L
                    val durationMin = ((stopSec - startSec) / 60).toInt().coerceAtLeast(1)
                    val url = try {
                        viewModel.getTimeshiftUrlFor(row.serverIndex, row.streamId, startSec, durationMin)
                    } catch (_: Exception) {
                        Toast.makeText(this@HomeActivity, "Couldn't open that replay", Toast.LENGTH_SHORT).show()
                        return@launch
                    }
                    val title = "${row.name} — ${program.title}"
                    if (row.serverIndex == -1) {
                        openPlayer(
                            url, title, row.streamId,
                            catchupStartSec = startSec, catchupDurationMin = durationMin, catchupChannelName = row.name
                        )
                    } else {
                        openPlayer(
                            url, title, -1,
                            serverIndex = row.serverIndex, mergedStreamId = row.streamId,
                            catchupStartSec = startSec, catchupDurationMin = durationMin, catchupChannelName = row.name
                        )
                    }
                }
            }
        )

        binding.rvCategories.layoutManager = LinearLayoutManager(this)
        binding.rvCategories.adapter = categoryAdapter
        GroupHeadingDecoration.attach(binding.rvCategories, com.iptvapp.util.RackAccent.now(prefs).start)
        binding.rvChannels.layoutManager = LinearLayoutManager(this)
        binding.rvChannels.adapter = channelAdapter

        binding.rvWhatsOnNow?.layoutManager = LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        binding.rvWhatsOnNow?.adapter = whatsOnNowAdapter

        // Scrolling either list while it's showing (landscape) counts as active browsing —
        // resets the same idle timer picking a channel does, so actively scrolling a long
        // list for more than 10s doesn't get the column yanked away mid-browse.
        val resetOnScroll = object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                if (isLandscapeMode() && !contentColumnCollapsed) scheduleContentAutoCollapse()
            }
        }
        binding.rvCategories.addOnScrollListener(resetOnScroll)
        binding.rvChannels.addOnScrollListener(resetOnScroll)

        // Feature A follow-up: phones have no D-pad focus traversal, so the Movies list (VodAdapter,
        // shown in binding.rvChannels when its adapter is vodAdapter) never gets a real
        // View.OnFocusChangeListener callback from touch scrolling — TilePreviewPlayer's TV-only
        // wiring in VodAdapter.bind() sits unused on phone. This listener fakes an equivalent
        // "focused tile" by picking whichever row is closest to rvChannels' vertical center once
        // scrolling settles, and drives the exact same TilePreviewPlayer.onTileFocused/onTileUnfocused
        // calls the D-pad path already makes — same urlProvider, same Settings toggle, same
        // BandwidthBudgetManager gate (all inside viewModel.getVodPreviewUrl). Deliberately does NOT
        // fire on every onScrolled pixel delta — only when the list stops moving (SCROLL_STATE_IDLE),
        // matching Netflix-row-style settle-then-preview behavior instead of spamming focus churn.
        binding.rvChannels.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                if (newState == RecyclerView.SCROLL_STATE_IDLE) {
                    updateCenteredVodPreview(recyclerView)
                }
            }
        })
    }

    private var centeredVodPreviewKey: String? = null

    /** Finds the VodAdapter.ViewHolder row currently closest to rvChannels' vertical center and
     * drives TilePreviewPlayer for it, matching the D-pad focus behavior VodAdapter already wires
     * up for TV. No-op unless rvChannels' current adapter is vodAdapter (i.e. the Movies tab is the
     * one actually showing) — every other tab/adapter this shared RecyclerView hosts is untouched. */
    private fun updateCenteredVodPreview(recyclerView: RecyclerView) {
        if (recyclerView.adapter !== vodAdapter) return
        val lm = recyclerView.layoutManager as? LinearLayoutManager ?: return
        val first = lm.findFirstVisibleItemPosition()
        val last = lm.findLastVisibleItemPosition()
        if (first < 0 || last < 0) return

        val rvCenter = recyclerView.top + recyclerView.height / 2
        var bestPos = -1
        var bestDist = Int.MAX_VALUE
        for (pos in first..last) {
            val child = lm.findViewByPosition(pos) ?: continue
            val childCenter = child.top + child.height / 2
            val dist = kotlin.math.abs(childCenter - (rvCenter - recyclerView.top))
            if (dist < bestDist) {
                bestDist = dist
                bestPos = pos
            }
        }
        if (bestPos < 0) return

        val row = vodAdapter.currentList.getOrNull(bestPos) as? VodRow.Item ?: run {
            // Centered row is a header (e.g. "★ Favorites") — no tile to preview; clear any stale highlight.
            centeredVodPreviewKey?.let { TilePreviewPlayer.onTileUnfocused(it) }
            centeredVodPreviewKey = null
            clearVodCenteredHighlight(recyclerView)
            return
        }
        val newKey = row.vod.streamId.toString()
        if (newKey == centeredVodPreviewKey) return // already the centered/previewing tile

        centeredVodPreviewKey?.let { TilePreviewPlayer.onTileUnfocused(it) }
        clearVodCenteredHighlight(recyclerView)
        centeredVodPreviewKey = newKey

        val holder = recyclerView.findViewHolderForAdapterPosition(bestPos) as? VodAdapter.ViewHolder ?: return
        holder.binding.root.isSelected = true
        // Same call shape VodAdapter.ViewHolder.bind() already makes from its D-pad
        // OnFocusChangeListener — reuses viewModel.getVodPreviewUrl, which itself re-checks the
        // Settings "auto-preview" toggle and BandwidthBudgetManager.isNearOrOverBudget every call,
        // so this phone trigger path gets both gates for free without reimplementing them here.
        TilePreviewPlayer.onTileFocused(recyclerView.context, newKey, holder.binding.playerVodPreview) {
            viewModel.getVodPreviewUrl(row.vod)
        }
    }

    /** Clears the fake-focus highlight (View.isSelected, see focus_selector.xml's state_selected
     * variant) from whichever VodAdapter row currently has it — RecyclerView may have recycled the
     * view since it was set, so this scans currently-bound holders rather than keeping a View ref. */
    private fun clearVodCenteredHighlight(recyclerView: RecyclerView) {
        for (i in 0 until recyclerView.childCount) {
            val child = recyclerView.getChildAt(i)
            if (child.isSelected) child.isSelected = false
        }
    }

    private fun setupTabs() {
        binding.tabLayout.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab?) {
                viewModel.lastTabPosition = tab?.position ?: 0
                val vodTab = tab?.position == TAB_MOVIES || tab?.position == TAB_SERIES
                binding.btnVodSort?.visibility = if (vodTab) View.VISIBLE else View.GONE
                // Portrait's top bar has no room for both: Sort takes the phone remote's place on the
                // Movies and Series tabs, so the search box stays usable on narrow phones.
                if (resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_PORTRAIT) {
                    binding.btnPhoneRemote?.visibility = if (vodTab) View.GONE else View.VISIBLE
                }
                binding.providersModeRow?.visibility = if (tab?.position == TAB_PROVIDERS) View.VISIBLE else View.GONE
                binding.guideModeRow?.visibility = if (tab?.position == TAB_GUIDE) View.VISIBLE else View.GONE
                // Switching TO Providers from a different tab counts as a fresh visit — the
                // "jump to the playing channel" behavior gets one shot; every tap after that
                // (via onTabReselected below) just steps back one level instead. Also always
                // reset back to Live mode on a fresh visit, same reasoning.
                if (tab?.position != TAB_PROVIDERS) {
                    providersTabVisitedSinceTabSwitch = false
                    providersMode = ProvidersMode.LIVE
                    setProvidersModeButtonHighlight()
                }
                // Favorites-only — see HomeViewModel.loadWhatsOnNow's kdoc. showFavorites() below
                // shows/populates it again on that tab; every other tab just hides it here rather
                // than repeating a hide call in each individual show* function.
                if (tab?.position != TAB_FAVORITES) {
                    binding.tvWhatsOnNowHeader?.visibility = View.GONE
                    binding.rvWhatsOnNow?.visibility = View.GONE
                }
                when (tab?.position) {
                    TAB_HOME -> showHome()
                    TAB_FAVORITES -> showFavorites()
                    TAB_PROVIDERS -> showAllProviders()
                    TAB_LIVE -> showLive()
                    TAB_CATEGORIES -> showFavCategories()
                    TAB_MOVIES -> showVod()
                    TAB_SERIES -> showSeries()
                    TAB_GUIDE -> showGuide()
                    TAB_HISTORY -> showWatching()
                }
                // Home says so itself (showHome), also when it opens on it.
                if (tab != null && tab.position != TAB_HOME) phone?.entered(tab.position)
            }
            override fun onTabUnselected(tab: TabLayout.Tab?) {
                tab?.let { phone?.leaving(it.position) }
                if (tab?.position == TAB_GUIDE) {
                    binding.guideModeRow?.visibility = View.GONE
                }
                if (tab?.position == TAB_HOME) homeRefreshJob?.cancel()
            }
            override fun onTabReselected(tab: TabLayout.Tab?) {}
        })
        // Long-press the Series tab for a "Continue Watching" ticker — same discoverability
        // pattern as long-pressing "What's On" for the live-channel up-next ticker, rather than
        // adding a new always-visible button.
        binding.tabLayout.getTabAt(TAB_SERIES)?.view?.setOnLongClickListener {
            showContinueSeriesTicker()
            true
        }
    }

    private fun setupSearch() {
        binding.etSearch.setOnEditorActionListener { _, _, _ ->
            val query = binding.etSearch.text.toString()
            // HOME has no list of its own to filter: a submitted query goes to the search for
            // everything (only on submit — the live filter below would interrupt the typing).
            if (binding.tabLayout.selectedTabPosition == TAB_HOME) {
                if (query.isNotBlank()) {
                    binding.etSearch.setText("")
                    openSearch(query)
                }
            } else {
                dispatchSearch(query)
            }
            true
        }
        binding.etSearch.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) {
                val query = s.toString()
                binding.btnClearSearch?.visibility = if (query.isNotEmpty()) View.VISIBLE else View.GONE
                // The mic and the clear button share the end of the box: mic when it's empty.
                binding.btnVoiceSearch?.visibility = if (query.isEmpty()) View.VISIBLE else View.GONE
                if (query.length >= 2 || query.isEmpty()) {
                    searchDebounceJob?.cancel()
                    searchDebounceJob = lifecycleScope.launch {
                        kotlinx.coroutines.delay(120)
                        dispatchSearch(query)
                    }
                }
            }
        })
        binding.btnVoiceSearch?.setOnClickListener { startVoiceTune() }
        binding.btnClearSearch?.setOnClickListener {
            binding.etSearch.setText("")
            binding.etSearch.clearFocus()
            // clearFocus() alone only removes the visual focus ring — the keyboard/cursor stays
            // up until the IME is explicitly told to hide.
            val imm = getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
            imm.hideSoftInputFromWindow(binding.etSearch.windowToken, 0)
        }
    }

    // One search across every provider and content type (see SearchActivity) — distinct from
    // etSearch above, which only searches whatever single provider/content-type tab is open.
    // A channel or replay picked there comes back through timelineLauncher, like a guide pick.
    private fun openSearch(query: String? = null) {
        timelineLauncher.launch(Intent(this, com.iptvapp.ui.search.SearchActivity::class.java).apply {
            if (!query.isNullOrBlank()) putExtra(com.iptvapp.ui.search.SearchActivity.EXTRA_QUERY, query)
        })
    }

    private fun dispatchSearch(query: String) {
        when (binding.tabLayout.selectedTabPosition) {
            // HOME: nothing to filter while typing (see setupSearch's editor action).
            TAB_HOME -> {}
            TAB_MOVIES -> viewModel.searchVod(query)
            TAB_SERIES -> viewModel.searchSeries(query)
            TAB_LIVE, TAB_CATEGORIES -> {
                if (query.isBlank()) {
                    // Back to whichever tab this actually is, not a dead end — Live and
                    // Categories share combinedLiveChannels/liveChannelAdapter but have different
                    // "no search" views (every category vs. just favorited ones).
                    if (binding.tabLayout.selectedTabPosition == TAB_LIVE) showLive() else showFavCategories()
                } else {
                    // searchCombinedLive() writes into combinedLiveChannels, the same source
                    // Live/Categories already render from via the always-running collector — no
                    // adapter swap needed, liveChannelAdapter is already active for both tabs.
                    viewModel.searchCombinedLive(query)
                    landscapeShowChannelsMode()
                    binding.rvCategories.visibility = View.GONE
                }
            }
            TAB_FAVORITES -> {
                if (query.isBlank()) {
                    // Back to the genre-filtered view, not a dead end.
                    showFavorites()
                } else {
                    // searchFavorites() writes into combinedFavorites (primary + merged), same
                    // source the existing combinedFavorites collector renders via
                    // combinedFavoriteAdapter — no adapter swap needed here, unlike before when
                    // search wrote into the primary-only _channels and needed channelAdapter.
                    viewModel.searchFavorites(query)
                    landscapeShowChannelsMode()
                    binding.rvCategories.visibility = View.GONE
                    binding.rvChannels.adapter = combinedFavoriteAdapter
                }
            }
            TAB_PROVIDERS -> {
                if (query.isBlank()) {
                    // Back to wherever the server/category drill-down was, not a dead end.
                    when (providersMode) {
                        ProvidersMode.MOVIES -> showAllProvidersMoviesFromTop()
                        ProvidersMode.SERIES -> showAllProvidersSeriesFromTop()
                        ProvidersMode.LIVE -> showAllProviders()
                    }
                } else {
                    // searchMergedVod/searchMergedSeries existed in the ViewModel since those
                    // features shipped but were never actually called from here — search only
                    // ever worked for Live mode in the Providers tab.
                    when (providersMode) {
                        ProvidersMode.MOVIES -> {
                            viewModel.searchMergedVod(query)
                            landscapeShowChannelsMode()
                            binding.rvCategories.visibility = View.GONE
                            binding.rvChannels.adapter = mergedVodAdapter
                            mergedVodAdapter.submitVodList(viewModel.mergedVod.value)
                        }
                        ProvidersMode.SERIES -> {
                            viewModel.searchMergedSeries(query)
                            landscapeShowChannelsMode()
                            binding.rvCategories.visibility = View.GONE
                            binding.rvChannels.adapter = mergedSeriesAdapter
                            mergedSeriesAdapter.submitSeriesList(viewModel.mergedSeries.value)
                        }
                        ProvidersMode.LIVE -> {
                            viewModel.searchMergedChannels(query)
                            landscapeShowChannelsMode()
                            binding.rvCategories.visibility = View.GONE
                            binding.rvChannels.adapter = mergedChannelAdapter
                            mergedChannelAdapter.submitList(viewModel.mergedChannels.value)
                        }
                    }
                }
            }
            else -> viewModel.searchChannels(query)
        }
    }
        private fun showLive() {
        // activeGenre used to stay set forever once you tapped a genre chip (e.g. "Movies"),
        // since nothing ever cleared it — leaving Live and coming back later (even a whole app
        // session later) kept silently re-applying that old filter, showing only that genre's
        // categories instead of the full list, with no visible indication why. Genre filtering
        // is meant to be a within-session shortcut, not a sticky setting.
        activeGenre = null
        landscapeShowCategoriesMode()
        binding.rvCategories.visibility = View.VISIBLE
        binding.rvCategories.adapter = liveCategoryAdapter
        binding.rvChannels.adapter = liveChannelAdapter
        // In portrait, categories and channels are two always-visible side-by-side panes (not
        // toggled like in landscape) — without this, switching here from Favorites left the
        // right-hand pane showing that folder's channels until the new category's load
        // happened to land, making it look like a category/folder was already selected.
        liveChannelAdapter.submitList(emptyList())
        val rows = viewModel.combinedLiveCategories.value
        // updateGenreChips only ever reads categoryName for keyword-matching (see
        // GENRE_KEYWORDS detection below) — synthesizing bare CategoryEntity stand-ins for
        // merged rows lets it stay unchanged rather than genericizing it for one caller.
        updateGenreChips(rows.map { row ->
            row.category ?: com.iptvapp.data.local.entities.CategoryEntity(
                categoryId = row.id, categoryName = row.mergedCategoryName ?: "", parentId = 0, type = "merged_category"
            )
        })
        val filtered = genreFilterLiveRows(rows)
        liveCategoryAdapter.submitList(filtered)
        if (filtered.isNotEmpty()) {
            val current = viewModel.selectedCombinedCategoryRow()
            if (viewModel.hasSelectedCombinedCategory() && current != null) {
                viewModel.selectCombinedCategory(current)
                liveCategoryAdapter.setSelectedId(current.id)
            } else {
                viewModel.selectCombinedCategory(filtered.first())
                liveCategoryAdapter.setSelectedId(filtered.first().id)
            }
        }
    }

    private fun genreFilter(cats: List<com.iptvapp.data.local.entities.CategoryEntity>): List<com.iptvapp.data.local.entities.CategoryEntity> {
        val genre = activeGenre ?: return cats
        val keywords = GENRE_KEYWORDS[genre] ?: return cats
        return cats.filter { cat -> keywords.any { kw -> cat.categoryName.contains(kw, ignoreCase = true) } }
    }

    // Genre chips only ever came from provider-supplied category NAMES (see GENRE_KEYWORDS) —
    // applies identically to merged-provider category rows, matching by the same name text.
    private fun genreFilterLiveRows(rows: List<LiveCategoryRow>): List<LiveCategoryRow> {
        val genre = activeGenre ?: return rows
        val keywords = GENRE_KEYWORDS[genre] ?: return rows
        return rows.filter { row ->
            val name = row.category?.categoryName ?: row.mergedCategoryName ?: return@filter false
            keywords.any { kw -> name.contains(kw, ignoreCase = true) }
        }
    }

    // Portrait shows these in a horizontal scrolling row above the category list; landscape
    // shows them in a vertical column to the right of the channel list instead (so they
    // don't eat into the categories column's height there) — both containers are filled
    // from the same detected-genre list, just laid out differently per orientation.
    // Landscape's column is further gated to the Favorites tab only, per explicit request —
    // every other tab's own setGenreFilterVisible(true) call sites are unchanged (portrait's
    // row still shows for them exactly as before), this only narrows the landscape column.
    private fun setGenreFilterVisible(wanted: Boolean) {
        // A phone in Cinematic has the categories themselves above Live TV, and its own way into Movies and Series.
        val visible = wanted && (phone == null || binding.tabLayout.selectedTabPosition == TAB_FAVORITES)
        binding.genreFilterScroll?.visibility = if (visible) View.VISIBLE else View.GONE
        val tab = binding.tabLayout.selectedTabPosition
        // Series too where Roost's load by group: the column is then the only way to open one (a car box is always landscape).
        val opensGroups = tab == TAB_SERIES && viewModel.loadsByGroup.value && viewModel.seriesGroups.value.isNotEmpty()
        val showColumn = visible && isLandscapeMode() && (tab == TAB_FAVORITES || opensGroups)
        binding.root.findViewById<View?>(R.id.genreFilterColumn)?.visibility =
            if (showColumn) View.VISIBLE else View.GONE
        if (showColumn) applyGenreFilterColumnCollapsedState()
    }

    // Landscape-only — the vertical genre chip column on the right can eat noticeable width
    // from the mini player, so it's collapsible down to just its toggle button. Session-only
    // (not persisted), reset on every fresh visibility pass via applyGenreFilterColumnCollapsedState.
    private var genreFilterColumnCollapsed = false

    private fun applyGenreFilterColumnCollapsedState() {
        val scrollColumn = binding.root.findViewById<View?>(R.id.genreFilterScrollColumn) ?: return
        val toggle = binding.root.findViewById<android.widget.ImageButton?>(R.id.btnGenreFilterCollapse) ?: return
        scrollColumn.visibility = if (genreFilterColumnCollapsed) View.GONE else View.VISIBLE
        toggle.setImageResource(
            if (genreFilterColumnCollapsed) android.R.drawable.ic_media_next else android.R.drawable.ic_media_previous
        )
    }

    private fun buildGenreChip(genre: String, selected: Boolean, vertical: Boolean): View {
        return buildGenreChipView(genre, selected, vertical) {
            activeGenre = if (genre == "All") null else genre
            val filtered = genreFilter(viewModel.liveCategories.value)
            categoryAdapter.resetSelection()
            submitCategories(filtered)
            if (filtered.isNotEmpty()) viewModel.selectLiveCategory(filtered.first().categoryId)
            updateGenreChips(viewModel.liveCategories.value)
        }
    }

    /** Shared visual builder for the pill-shaped genre/category filter chips — Live channels
     * filter by keyword-matched categories, Series folders filter by the provider's own genre
     * tag, but both are the same chip look-and-feel with a different click action. */
    private fun buildGenreChipView(label: String, selected: Boolean, vertical: Boolean, onClick: () -> Unit): View {
        if (phone != null) return android.widget.TextView(this).apply {
            val style = com.iptvapp.ui.cinematic.CinePhone.style(this@HomeActivity)
            text = label
            textSize = 14f
            typeface = androidx.core.content.res.ResourcesCompat.getFont(this@HomeActivity, R.font.barlow_medium)
            gravity = android.view.Gravity.CENTER
            style.chip(this, selected)
            setPadding(style.dp(14), 0, style.dp(14), 0)
            layoutParams = android.widget.LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, resources.getDimensionPixelSize(R.dimen.cp_chip)).also { it.marginEnd = style.dp(8) }
            isFocusable = true
            setOnClickListener { onClick() }
        }
        return android.widget.TextView(this).apply {
            text = label
            textSize = 12f
            setTextColor(if (selected) 0xFFFFFFFF.toInt() else 0xFFCCCCCC.toInt())
            gravity = android.view.Gravity.CENTER
            typeface = if (selected) android.graphics.Typeface.DEFAULT_BOLD else android.graphics.Typeface.DEFAULT
            background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.RECTANGLE
                cornerRadius = 32f
                if (selected) {
                    val end = currentAccentEnd
                    if (end != null) {
                        orientation = android.graphics.drawable.GradientDrawable.Orientation.LEFT_RIGHT
                        colors = intArrayOf(currentAccent, end)
                    } else {
                        setColor(currentAccent)
                    }
                } else {
                    setColor(0xFF2A2A2A.toInt())
                    setStroke(2, 0xFF555555.toInt())
                }
            }
            if (vertical) {
                setPadding(20, 16, 20, 16)
                layoutParams = android.view.ViewGroup.MarginLayoutParams(
                    android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                    android.view.ViewGroup.LayoutParams.WRAP_CONTENT
                ).also { it.bottomMargin = 8 }
            } else {
                setPadding(24, 0, 24, 0)
                layoutParams = android.view.ViewGroup.MarginLayoutParams(
                    android.view.ViewGroup.LayoutParams.WRAP_CONTENT, 72
                ).also { it.marginEnd = 8 }
            }
            setOnClickListener { onClick() }
        }
    }

    private fun updateGenreChips(allCats: List<com.iptvapp.data.local.entities.CategoryEntity>) {
        val horizontalContainer = binding.genreChipContainer
        val verticalContainer = binding.root.findViewById<android.widget.LinearLayout?>(R.id.genreChipContainerVertical)
        horizontalContainer?.removeAllViews()
        verticalContainer?.removeAllViews()
        val detected = GENRE_KEYWORDS.keys.filter { genre ->
            val keywords = GENRE_KEYWORDS[genre]!!
            keywords.isEmpty() || allCats.any { cat -> keywords.any { kw -> cat.categoryName.contains(kw, ignoreCase = true) } }
        }
        if (detected.size <= 1) {
            setGenreFilterVisible(false)
            return
        }
        setGenreFilterVisible(true)
        val selectedGenre = activeGenre ?: "All"
        for (genre in detected) {
            val selected = (genre == selectedGenre)
            horizontalContainer?.addView(buildGenreChip(genre, selected, vertical = false))
            verticalContainer?.addView(buildGenreChip(genre, selected, vertical = true))
        }
    }

    // Now shows pinned/favorite categories from EVERY configured provider (primary + merged),
    // color-coded the same way the Live tab is, instead of only the primary provider's.
    private fun showFavCategories() {
        landscapeShowCategoriesMode()
        setGenreFilterVisible(false)
        binding.rvCategories.visibility = View.VISIBLE
        binding.rvCategories.adapter = liveCategoryAdapter
        binding.rvChannels.adapter = liveChannelAdapter
        liveChannelAdapter.submitList(emptyList())
        val favRows = viewModel.combinedFavoriteLiveCategories.value
        liveCategoryAdapter.submitList(favRows)
        if (favRows.isNotEmpty()) {
            viewModel.selectCombinedCategory(favRows.first())
            liveCategoryAdapter.setSelectedId(favRows.first().id)
        }
    }

    private fun showVod() {
        if (phone != null) return // CinePhoneLibrary
        landscapeShowCategoriesMode()
        binding.rvCategories.visibility = View.VISIBLE
        binding.rvCategories.adapter = categoryAdapter
        binding.rvChannels.adapter = vodAdapter
        vodCategoriesAutoSelected = false
        val cats = viewModel.vodCategories.value
        updateVodGenreChips(cats)
        submitFilteredVodCategories(cats)
    }

    private fun showSeries() {
        if (phone != null) return // CinePhoneLibrary
        viewModel.ensureSeriesCatalog()
        landscapeShowChannelsMode()
        binding.rvCategories.visibility = View.GONE
        binding.rvChannels.adapter = seriesAdapter
        updateSeriesGenreChips(viewModel.series.value)
        submitFilteredSeries(viewModel.series.value)
    }

    private var activeSeriesGenre: String? = null
    // "Watched" acts as its own pseudo-genre chip (not a real genre bucket) — selecting it
    // filters to series with >=1 finished episode instead of a genre keyword match, so it's
    // tracked separately and takes priority over activeSeriesGenre when both would apply.
    private var showWatchedSeriesOnly = false
    // "Because You Watched" — same pseudo-chip mechanism as showWatchedSeriesOnly, but filters
    // to UNWATCHED series sharing a genre bucket with anything in watch history (computed by
    // HomeViewModel.computeBecauseYouWatchedSeries). Mutually exclusive with the other two.
    private var showBecauseYouWatchedSeries = false

    private fun seriesBuckets(series: com.iptvapp.data.local.entities.SeriesEntity): List<String> =
        com.iptvapp.util.GenreBuckets.bucketsFor(series.genre?.split(",").orEmpty())

    private fun seriesGenres(list: List<com.iptvapp.data.local.entities.SeriesEntity>): List<String> =
        com.iptvapp.util.GenreBuckets.presentBuckets(list.map { it.genre?.split(",").orEmpty() })

    private fun watchedSeriesIds(): Set<Int> = viewModel.watchHistoryEpisodes.value.map { it.seriesId }.toSet()

    private fun seriesGenreFilter(list: List<com.iptvapp.data.local.entities.SeriesEntity>): List<com.iptvapp.data.local.entities.SeriesEntity> {
        if (showBecauseYouWatchedSeries) {
            val recommendedIds = viewModel.computeBecauseYouWatchedSeries().map { it.seriesId }.toSet()
            return list.filter { it.seriesId in recommendedIds }
        }
        if (showWatchedSeriesOnly) {
            val watchedIds = watchedSeriesIds()
            return list.filter { it.seriesId in watchedIds }
        }
        val genre = activeSeriesGenre ?: return list
        LibraryGroups.idOf(genre)?.let { id -> return list.filter { it.categoryId == id } }
        return list.filter { genre in seriesBuckets(it) }
    }

    private fun submitFilteredSeries(list: List<com.iptvapp.data.local.entities.SeriesEntity>) {
        seriesAdapter.submitSeriesList(viewModel.applySeriesSort(seriesGenreFilter(list)))
    }

    private fun updateSeriesGenreChips(allSeries: List<com.iptvapp.data.local.entities.SeriesEntity>) {
        val horizontalContainer = binding.genreChipContainer
        val verticalContainer = binding.root.findViewById<android.widget.LinearLayout?>(R.id.genreChipContainerVertical)
        horizontalContainer?.removeAllViews()
        verticalContainer?.removeAllViews()
        val genres = seriesGenres(allSeries)
        val hasWatched = viewModel.watchHistoryEpisodes.value.isNotEmpty()
        val hasRecommendations = hasWatched && viewModel.computeBecauseYouWatchedSeries().isNotEmpty()
        val groups = if (viewModel.loadsByGroup.value) viewModel.seriesGroups.value else emptyList()
        if (genres.isEmpty() && !hasWatched && groups.isEmpty()) {
            setGenreFilterVisible(false)
            return
        }
        val openGroup = LibraryGroups.idOf(activeSeriesGenre)
        if (activeSeriesGenre != null && genres.none { it.equals(activeSeriesGenre, ignoreCase = true) } && groups.none { it.categoryId == openGroup }) {
            activeSeriesGenre = null
        }
        if (!hasWatched) showWatchedSeriesOnly = false
        if (!hasRecommendations) showBecauseYouWatchedSeries = false
        setGenreFilterVisible(true)
        val noPseudoChipSelected = !showWatchedSeriesOnly && !showBecauseYouWatchedSeries && activeSeriesGenre == null
        val allChip = buildSeriesGenreChip("All", noPseudoChipSelected)
        horizontalContainer?.addView(allChip)
        verticalContainer?.addView(buildSeriesGenreChip("All", noPseudoChipSelected, vertical = true))
        if (groups.isNotEmpty()) {
            val open = openGroup != null && !showWatchedSeriesOnly && !showBecauseYouWatchedSeries
            horizontalContainer?.addView(buildSeriesGroupsChip(groups, open, vertical = false))
            verticalContainer?.addView(buildSeriesGroupsChip(groups, open, vertical = true))
        }
        if (hasWatched) {
            horizontalContainer?.addView(buildWatchedSeriesChip(showWatchedSeriesOnly))
            verticalContainer?.addView(buildWatchedSeriesChip(showWatchedSeriesOnly, vertical = true))
        }
        if (hasRecommendations) {
            horizontalContainer?.addView(buildBecauseYouWatchedSeriesChip(showBecauseYouWatchedSeries))
            verticalContainer?.addView(buildBecauseYouWatchedSeriesChip(showBecauseYouWatchedSeries, vertical = true))
        }
        for (genre in genres) {
            val selected = !showWatchedSeriesOnly && !showBecauseYouWatchedSeries && activeSeriesGenre?.equals(genre, ignoreCase = true) == true
            horizontalContainer?.addView(buildSeriesGenreChip(genre, selected))
            verticalContainer?.addView(buildSeriesGenreChip(genre, selected, vertical = true))
        }
    }

    private fun buildSeriesGenreChip(genre: String, selected: Boolean, vertical: Boolean = false): View {
        return buildGenreChipView(genre, selected, vertical) {
            activeSeriesGenre = if (genre == "All") null else genre
            showWatchedSeriesOnly = false
            showBecauseYouWatchedSeries = false
            updateSeriesGenreChips(viewModel.series.value)
            submitFilteredSeries(viewModel.series.value)
        }
    }

    /** Roost's series groups, whose shows load when one is chosen. */
    private fun buildSeriesGroupsChip(groups: List<CategoryEntity>, selected: Boolean, vertical: Boolean): View =
        buildGenreChipView(LibraryGroups.chipLabel(activeSeriesGenre.takeIf { selected }, groups), selected, vertical) {
            LibraryGroups.pick(this, prefs, "series", groups, viewModel.groupHeadings.value, activeSeriesGenre, viewModel.groupTitles.value["series"].orEmpty()) { genre ->
                activeSeriesGenre = genre
                showWatchedSeriesOnly = false
                showBecauseYouWatchedSeries = false
                LibraryGroups.idOf(genre)?.let { viewModel.openGroup("series", it) }
                updateSeriesGenreChips(viewModel.series.value)
                submitFilteredSeries(viewModel.series.value)
            }
        }.also {
            // A long name doesn't take its room from the player beside it.
            (it as? android.widget.TextView)?.apply { maxWidth = ((if (vertical) 120 else 240) * resources.displayMetrics.density).toInt(); maxLines = if (vertical) 2 else 1; ellipsize = android.text.TextUtils.TruncateAt.END }
        }

    private fun buildWatchedSeriesChip(selected: Boolean, vertical: Boolean = false): View {
        return buildGenreChipView("Watched", selected, vertical) {
            showWatchedSeriesOnly = true
            showBecauseYouWatchedSeries = false
            updateSeriesGenreChips(viewModel.series.value)
            submitFilteredSeries(viewModel.series.value)
        }
    }

    private fun buildBecauseYouWatchedSeriesChip(selected: Boolean, vertical: Boolean = false): View {
        return buildGenreChipView("Because You Watched", selected, vertical) {
            showBecauseYouWatchedSeries = true
            showWatchedSeriesOnly = false
            updateSeriesGenreChips(viewModel.series.value)
            submitFilteredSeries(viewModel.series.value)
        }
    }

    private var activeVodGenre: String? = null

    // Movies already have real provider categories (unlike Series), but those raw category
    // names are just as messy ("4K NEW MOVIES 2024", "ACTION MOVIES USA", ...) — bucketing
    // them by the same keyword folders turns dozens of one-off categories into a handful of
    // genre folders, same treatment as the Series tab.
    private fun vodCategoryBuckets(cat: com.iptvapp.data.local.entities.CategoryEntity): List<String> =
        com.iptvapp.util.GenreBuckets.bucketsFor(listOf(cat.categoryName))

    private fun vodGenres(cats: List<com.iptvapp.data.local.entities.CategoryEntity>): List<String> =
        com.iptvapp.util.GenreBuckets.presentBuckets(cats.map { listOf(it.categoryName) })

    private fun vodCategoryFilter(cats: List<com.iptvapp.data.local.entities.CategoryEntity>): List<com.iptvapp.data.local.entities.CategoryEntity> {
        val genre = activeVodGenre ?: return cats
        return cats.filter { genre in vodCategoryBuckets(it) }
    }

    // vodCategories is a persistent StateFlow that can re-emit for reasons unrelated to actually
    // switching categories (health checks, EPG refresh, etc. touching shared state) — the
    // pinned "★ Favorites" row gave a real reason to navigate away from the auto-selected first
    // category for the first time, and every one of those re-emissions was calling
    // selectVodCategory(filtered.first().categoryId) again, silently snapping back to category 1
    // a moment after tapping anything else (Favorites or another category). Only auto-select on
    // a genuinely fresh entry into Movies now.
    private var vodCategoriesAutoSelected = false

    private fun submitFilteredVodCategories(cats: List<com.iptvapp.data.local.entities.CategoryEntity>) {
        val filtered = vodCategoryFilter(cats)
        // "★ Favorites" pinned above the real categories — purely a display/entry-point row,
        // not counted as a real category for auto-selecting the first one below (that should
        // still land you on an actual category's movies on first entry, same as before).
        val favoritesRow = com.iptvapp.data.local.entities.CategoryEntity(
            categoryId = VOD_FAVORITES_SENTINEL,
            categoryName = "★ Favorites",
            parentId = 0,
            type = "vod_category"
        )
        val watchedRows = if (viewModel.watchHistoryVod.value.isNotEmpty()) {
            listOf(
                com.iptvapp.data.local.entities.CategoryEntity(
                    categoryId = VOD_WATCHED_SENTINEL,
                    categoryName = "★ Watched",
                    parentId = 0,
                    type = "vod_category"
                ),
                com.iptvapp.data.local.entities.CategoryEntity(
                    categoryId = VOD_BECAUSE_YOU_WATCHED_SENTINEL,
                    categoryName = "Because You Watched",
                    parentId = 0,
                    type = "vod_category"
                )
            )
        } else emptyList()
        submitCategories(listOf(favoritesRow) + watchedRows + filtered)
        if (!vodCategoriesAutoSelected && filtered.isNotEmpty()) {
            vodCategoriesAutoSelected = true
            viewModel.selectVodCategory(filtered.first().categoryId)
        }
    }

    private fun updateVodGenreChips(allCats: List<com.iptvapp.data.local.entities.CategoryEntity>) {
        val horizontalContainer = binding.genreChipContainer
        val verticalContainer = binding.root.findViewById<android.widget.LinearLayout?>(R.id.genreChipContainerVertical)
        horizontalContainer?.removeAllViews()
        verticalContainer?.removeAllViews()
        val genres = vodGenres(allCats)
        if (genres.isEmpty()) {
            setGenreFilterVisible(false)
            return
        }
        if (activeVodGenre != null && genres.none { it.equals(activeVodGenre, ignoreCase = true) }) {
            activeVodGenre = null
        }
        setGenreFilterVisible(true)
        horizontalContainer?.addView(buildVodGenreChip("All", activeVodGenre == null))
        verticalContainer?.addView(buildVodGenreChip("All", activeVodGenre == null, vertical = true))
        for (genre in genres) {
            val selected = activeVodGenre?.equals(genre, ignoreCase = true) == true
            horizontalContainer?.addView(buildVodGenreChip(genre, selected))
            verticalContainer?.addView(buildVodGenreChip(genre, selected, vertical = true))
        }
    }

    private fun buildVodGenreChip(genre: String, selected: Boolean, vertical: Boolean = false): View {
        return buildGenreChipView(genre, selected, vertical) {
            activeVodGenre = if (genre == "All") null else genre
            categoryAdapter.resetSelection()
            updateVodGenreChips(viewModel.vodCategories.value)
            submitFilteredVodCategories(viewModel.vodCategories.value)
        }
    }

    private fun showWatching() {
        landscapeShowChannelsMode()
        setGenreFilterVisible(false)
        binding.rvCategories.visibility = View.GONE
        binding.rvChannels.adapter = watchingAdapter
        // Submit snapshot on entry — StateFlows won't re-emit if unchanged, so the adapter would
        // otherwise keep showing whatever the previous tab's list was.
        watchingAdapter.submitRows(
            viewModel.recentChannels.value.toList(),
            viewModel.continueWatching.value,
            viewModel.inProgressSeries.value
        )
    }

    // Browse-and-play merged view across every configured server (Settings > Providers).
    // 3-level drill-down (server -> category -> channels), same shape as Live, since a single
    // provider can itself have tens of thousands of channels. Merged favorites are viewed from
    // the main Favorites tab now (combined with primary favorites, auto genre-classified) —
    // this tab is purely a server/category browser; favoriting/folder-assignment per channel
    // still works via each row's star and long-press menu.
    // First switch INTO the Providers tab (onTabSelected, not a re-tap) — if a merged channel
    // is currently playing, jump straight to its server+category+row, matching the same
    // "go to where I'm actually watching" behavior Favorites already has for its own channels.
    // Every re-tap after this (onTabReselected -> stepBackProvidersOneLevel) just steps back
    // one level instead of re-jumping — this only fires once per visit to the tab.
    private fun showAllProviders() {
        if (providersTabVisitedSinceTabSwitch) {
            android.util.Log.d("ProvidersJump", "showAllProviders: skipped, already visited since tab switch")
            return
        }
        providersTabVisitedSinceTabSwitch = true
        val playingServerIndex = currentMiniServerIndex
        val playingStreamId = currentMiniMergedStreamId
        android.util.Log.d("ProvidersJump", "showAllProviders: serverIndex=$playingServerIndex streamId=$playingStreamId")
        if (playingServerIndex != -1 && playingStreamId != -1) {
            lifecycleScope.launch {
                // Same race as loadLastWatchedChannel()'s cold-boot lookup: onCreate's own
                // cold-start auto-refresh (clearForServer then upsertAll for this exact server)
                // can still be mid-flight when a fresh cold boot selects the Providers tab right
                // away, so a single-shot lookup here could land in that gap and return null even
                // though the channel is genuinely there moments later — silently falling back to
                // showAllProvidersFromTop() (unscrolled) instead of jumping to/highlighting the
                // actually-playing channel. Same short retry window rides it out.
                var channel: com.iptvapp.data.local.entities.MergedChannelEntity? = null
                for (attempt in 1..10) {
                    channel = viewModel.getMergedChannelByIndexAndId(playingServerIndex, playingStreamId)
                    if (channel != null) break
                    delay(300)
                }
                android.util.Log.d("ProvidersJump", "getMergedChannelByIndexAndId result: $channel")
                if (channel != null) {
                    jumpToPlayingMergedChannel(channel)
                    return@launch
                }
                showAllProvidersFromTop()
            }
        } else {
            showAllProvidersFromTop()
        }
    }

    /** Fills the shared folder list from [folders] for as long as it shows [mode]. One at a time: each
     * visit to a provider used to leave its own listener behind, and one of them emptied the list of
     * providers on the way back to it. */
    private var foldersJob: kotlinx.coroutines.Job? = null
    private fun <T> followFolders(folders: kotlinx.coroutines.flow.Flow<List<T>>, mode: ProvidersMode, showing: () -> Boolean, rows: (List<T>) -> List<CategoryEntity>) {
        foldersJob?.cancel()
        foldersJob = lifecycleScope.launch {
            folders.collect { if (binding.tabLayout.selectedTabPosition == TAB_PROVIDERS && providersMode == mode && showing()) categoryAdapter.submitList(rows(it)) }
        }
    }

    // Re-tapping Providers while already on it — plain one-level-back navigation, same shape
    // as every other tab's onTabReselected handler: channel list -> that server's category
    // list -> the top-level server picker. Never re-jumps to a playing channel.
    private fun stepBackProvidersOneLevel() {
        when (providersMode) {
            ProvidersMode.MOVIES -> { stepBackProvidersMoviesOneLevel(); return }
            ProvidersMode.SERIES -> { stepBackProvidersSeriesOneLevel(); return }
            ProvidersMode.LIVE -> {}
        }
        when {
            viewModel.isViewingMergedFavorites -> showAllProvidersFromTop()
            viewModel.hasMergedCategorySelected -> {
                val serverIndex = viewModel.selectedMergedServerIndex
                if (serverIndex != null) viewModel.selectMergedServer(serverIndex) // re-selecting clears category, keeps server
                landscapeShowCategoriesMode()
                setGenreFilterVisible(false)
                binding.rvCategories.visibility = View.VISIBLE
                binding.rvCategories.adapter = categoryAdapter
                binding.rvChannels.adapter = mergedChannelAdapter
                categoryAdapter.submitList(mergedCategoriesToSynthetic(viewModel.mergedCategories.value))
                followFolders(viewModel.mergedCategories, ProvidersMode.LIVE, { viewModel.selectedMergedServerIndex != null && !viewModel.hasMergedCategorySelected }, ::mergedCategoriesToSynthetic)
            }
            viewModel.selectedMergedServerIndex != null -> showAllProvidersFromTop()
            else -> showAllProvidersFromTop()
        }
    }

    private fun showAllProvidersFromTop() {
        viewModel.resetMergedSelection()
        landscapeShowCategoriesMode()
        setGenreFilterVisible(false)
        binding.rvCategories.visibility = View.VISIBLE
        binding.rvCategories.adapter = categoryAdapter
        binding.rvChannels.adapter = mergedChannelAdapter
        categoryAdapter.submitList(mergedServersToSynthetic(viewModel.mergedServers.value))
    }

    // Movies-mode equivalents of the three functions above — same drill-down shape (server ->
    // category -> items), but no "jump to currently playing" (merged VOD has no mini-player
    // resume state to jump back into in v1) and using mergedVodAdapter as the leaf list.
    private fun stepBackProvidersMoviesOneLevel() {
        when {
            viewModel.isViewingMergedVodFavorites -> showAllProvidersMoviesFromTop()
            viewModel.selectedMergedVodCategoryId != null || viewModel.mergedVod.value.isNotEmpty() -> {
                val serverIndex = viewModel.selectedMergedVodServerIndex
                if (serverIndex != null) viewModel.selectMergedVodServer(serverIndex)
                landscapeShowCategoriesMode()
                setGenreFilterVisible(false)
                binding.rvCategories.visibility = View.VISIBLE
                binding.rvCategories.adapter = categoryAdapter
                binding.rvChannels.adapter = mergedVodAdapter
                categoryAdapter.submitList(mergedVodCategoriesToSynthetic(viewModel.mergedVodCategories.value))
            }
            viewModel.selectedMergedVodServerIndex != null -> showAllProvidersMoviesFromTop()
            else -> showAllProvidersMoviesFromTop()
        }
    }

    private fun showAllProvidersMoviesFromTop() {
        viewModel.resetMergedVodSelection()
        landscapeShowCategoriesMode()
        setGenreFilterVisible(false)
        binding.rvCategories.visibility = View.VISIBLE
        binding.rvCategories.adapter = categoryAdapter
        binding.rvChannels.adapter = mergedVodAdapter
        categoryAdapter.submitList(mergedVodServersToSynthetic(viewModel.mergedVodServers.value))
    }

    // Series-mode equivalents of the Movies-mode functions above — same drill-down shape,
    // mergedSeriesAdapter as the leaf list (opens SeriesDetailActivity per tap).
    private fun stepBackProvidersSeriesOneLevel() {
        when {
            viewModel.isViewingMergedSeriesFavorites -> showAllProvidersSeriesFromTop()
            viewModel.selectedMergedSeriesCategoryId != null || viewModel.mergedSeries.value.isNotEmpty() -> {
                val serverIndex = viewModel.selectedMergedSeriesServerIndex
                if (serverIndex != null) viewModel.selectMergedSeriesServer(serverIndex)
                landscapeShowCategoriesMode()
                setGenreFilterVisible(false)
                binding.rvCategories.visibility = View.VISIBLE
                binding.rvCategories.adapter = categoryAdapter
                binding.rvChannels.adapter = mergedSeriesAdapter
                categoryAdapter.submitList(mergedSeriesCategoriesToSynthetic(viewModel.mergedSeriesCategories.value))
            }
            viewModel.selectedMergedSeriesServerIndex != null -> showAllProvidersSeriesFromTop()
            else -> showAllProvidersSeriesFromTop()
        }
    }

    private fun showAllProvidersSeriesFromTop() {
        viewModel.resetMergedSeriesSelection()
        landscapeShowCategoriesMode()
        setGenreFilterVisible(false)
        binding.rvCategories.visibility = View.VISIBLE
        binding.rvCategories.adapter = categoryAdapter
        binding.rvChannels.adapter = mergedSeriesAdapter
        categoryAdapter.submitList(mergedSeriesServersToSynthetic(viewModel.mergedSeriesServers.value))
    }

    /** Waits for the playing channel to be in its list, goes to it, and is done. */
    private var jumpJob: kotlinx.coroutines.Job? = null

    private fun jumpToPlayingMergedChannel(channel: com.iptvapp.data.local.entities.MergedChannelEntity) {
        landscapeShowChannelsMode()
        setGenreFilterVisible(false)
        binding.rvCategories.visibility = View.GONE
        binding.rvChannels.adapter = mergedChannelAdapter
        viewModel.selectMergedServer(channel.serverIndex)
        viewModel.selectMergedCategory(channel.categoryId)
        jumpJob?.cancel()
        jumpJob = lifecycleScope.launch {
            viewModel.mergedChannels.takeWhile { list ->
                if (viewModel.selectedMergedServerIndex != channel.serverIndex) return@takeWhile true
                mergedChannelAdapter.submitList(list)
                val pos = list.indexOfFirst { it.streamId == channel.streamId }
                if (pos >= 0) {
                    // scrollToPosition only scrolls the minimal distance needed to make the row
                    // visible, which usually lands it flush against the very top/bottom edge of
                    // the list — technically on-screen but easy to miss as "the focused row",
                    // and D-pad focus can land on it half-obscured. scrollToPositionWithOffset
                    // (0 = pin to the very top of the RecyclerView) matches every other
                    // jump-to-currently-playing-channel call site in this file.
                    binding.rvChannels.post {
                        (binding.rvChannels.layoutManager as? LinearLayoutManager)
                            ?.scrollToPositionWithOffset(pos, 0)
                    }
                }
                pos < 0
            }.collect()
        }
    }

    private val NO_CATEGORY_ID = "__uncategorized__"
    // Sentinel categoryId for the "★ Favorites" row prepended to each mode's server picker —
    // aggregates that mode's favorites across every configured secondary provider at once, see
    // HomeViewModel.selectMergedAllFavoritesAcrossServers/selectMergedVodAllFavoritesAcrossServers/
    // selectMergedSeriesAllFavoritesAcrossServers. Checked before the normal `.toInt()` parse in
    // onCategoryClick's server-picker branch for all three modes.
    private val FAVORITES_SERVER_SENTINEL = "__favorites__"
    // Sentinel categoryId for the "Show/Hide Hidden Categories" toggle row prepended to a
    // Movies/Series category list whenever that provider has at least one hidden category —
    // tapping it flips showingHiddenVodCategories/showingHiddenSeriesCategories and re-renders.
    private val SHOW_HIDDEN_CATEGORIES_SENTINEL = "__show_hidden_categories__"
    // Sentinel categoryId for the "★ Favorites" row pinned to the top of primary Movies' own
    // category list — same concept as FAVORITES_SERVER_SENTINEL above, just for a flat
    // category list instead of a server picker (primary Movies has no server-picker step).
    private val VOD_FAVORITES_SENTINEL = "__vod_favorites__"
    // Sentinel categoryId for the "★ Watched" row pinned alongside "★ Favorites" above — only
    // shown once viewModel.watchHistoryVod is non-empty (unlike Favorites, which is user-curated
    // and always shown even when empty).
    private val VOD_WATCHED_SENTINEL = "__vod_watched__"
    // Sentinel categoryId for the "Because You Watched" row pinned alongside "★ Watched" —
    // same "only shown once there's real data to back it" rule as Watched.
    private val VOD_BECAUSE_YOU_WATCHED_SENTINEL = "__vod_because_you_watched__"

    private fun mergedServersToSynthetic(list: List<com.iptvapp.data.local.entities.MergedServerSummary>): List<CategoryEntity> {
        val favoritesRow = CategoryEntity(
            categoryId = FAVORITES_SERVER_SENTINEL,
            categoryName = "★ Favorites",
            parentId = 0,
            type = "merged_server"
        )
        // serverIndex == -1 is always whichever provider is currently primary/active — its
        // channels are already fully browsable via the normal Live tab, so listing it again
        // here was redundant and confusing next to the other, actually-"extra" providers.
        return listOf(favoritesRow) + list.filter { it.serverIndex != -1 }.map {
            CategoryEntity(
                categoryId = it.serverIndex.toString(),
                categoryName = "${it.serverNickname} Live (${it.channelCount})",
                parentId = 0,
                type = "merged_server"
            )
        }
    }

    private fun mergedCategoriesToSynthetic(list: List<com.iptvapp.data.local.entities.MergedCategorySummary>): List<CategoryEntity> {
        val serverIndex = viewModel.selectedMergedServerIndex ?: -1
        val entities = list.map {
            CategoryEntity(
                // Scoped "$serverIndex:$categoryId" — plain categoryId can collide across
                // servers, and this is also what makes CategoryAdapter's shared
                // `categoryId in favoriteCategoryIds` star check collision-safe with zero
                // adapter changes. onCategoryClick strips this prefix back off before calling
                // selectMergedCategory.
                categoryId = "$serverIndex:${it.categoryId ?: NO_CATEGORY_ID}",
                categoryName = "${it.categoryName ?: "Uncategorized"} (${it.channelCount})",
                parentId = 0,
                type = "merged_category"
            )
        }
        val favoriteKeys = mergedFavoriteCategoryKeys
        return entities.sortedByDescending { it.categoryId in favoriteKeys }
    }

    // Movies-mode equivalents of the two synthetic-category converters above — same
    // CategoryAdapter-reuse trick (categoryAdapter is generic over CategoryEntity, so the
    // existing server-picker/category-picker UI works unchanged for VOD too), same
    // "$serverIndex:$categoryId" scoping to avoid cross-server id collisions. No favorite-star
    // sort here in v1 — merged VOD categories aren't pinnable the way merged channel categories
    // are (no equivalent of favoriteMergedCategoryKeys for VOD yet).
    private fun mergedVodServersToSynthetic(list: List<com.iptvapp.data.local.entities.MergedVodServerSummary>): List<CategoryEntity> {
        val favoritesRow = CategoryEntity(
            categoryId = FAVORITES_SERVER_SENTINEL,
            categoryName = "★ Favorites",
            parentId = 0,
            type = "merged_vod_server"
        )
        return listOf(favoritesRow) + list.filter { it.serverIndex != -1 }.map {
            CategoryEntity(
                categoryId = it.serverIndex.toString(),
                categoryName = "${it.serverNickname} Movies${LibraryGroups.count(it.vodCount)}",
                parentId = 0,
                type = "merged_vod_server"
            )
        }
    }

    private fun mergedVodCategoriesToSynthetic(list: List<com.iptvapp.data.local.entities.MergedVodCategorySummary>): List<CategoryEntity> {
        val serverIndex = viewModel.selectedMergedVodServerIndex ?: -1
        val hiddenKeys = hiddenMergedVodCategoryKeys
        val (hidden, visible) = list.partition { "$serverIndex:${it.categoryId ?: NO_CATEGORY_ID}" in hiddenKeys }
        val visibleRows = visible.map {
            CategoryEntity(
                categoryId = "$serverIndex:${it.categoryId ?: NO_CATEGORY_ID}",
                categoryName = "${it.categoryName ?: "Uncategorized"}${LibraryGroups.count(it.vodCount)}",
                parentId = 0,
                type = "merged_vod_category"
            )
        }
        val hiddenRows = if (showingHiddenVodCategories) hidden.map {
            CategoryEntity(
                categoryId = "$serverIndex:${it.categoryId ?: NO_CATEGORY_ID}",
                categoryName = "${it.categoryName ?: "Uncategorized"}${LibraryGroups.count(it.vodCount)}",
                parentId = 0,
                type = "merged_vod_category"
            )
        } else emptyList()
        val toggleRow = if (hidden.isNotEmpty()) listOf(
            CategoryEntity(
                categoryId = SHOW_HIDDEN_CATEGORIES_SENTINEL,
                categoryName = if (showingHiddenVodCategories) "▲ Hide Hidden Categories" else "👁 Show Hidden Categories (${hidden.size})",
                parentId = 0,
                type = "merged_vod_category"
            )
        ) else emptyList()
        return visibleRows + toggleRow + hiddenRows
    }

    // Series-mode equivalents of the two Movies-mode synthetic-category converters above.
    private fun mergedSeriesServersToSynthetic(list: List<com.iptvapp.data.local.entities.MergedSeriesServerSummary>): List<CategoryEntity> {
        val favoritesRow = CategoryEntity(
            categoryId = FAVORITES_SERVER_SENTINEL,
            categoryName = "★ Favorites",
            parentId = 0,
            type = "merged_series_server"
        )
        return listOf(favoritesRow) + list.filter { it.serverIndex != -1 }.map {
            CategoryEntity(
                categoryId = it.serverIndex.toString(),
                categoryName = "${it.serverNickname} Series${LibraryGroups.count(it.seriesCount)}",
                parentId = 0,
                type = "merged_series_server"
            )
        }
    }

    private fun mergedSeriesCategoriesToSynthetic(list: List<com.iptvapp.data.local.entities.MergedSeriesCategorySummary>): List<CategoryEntity> {
        val serverIndex = viewModel.selectedMergedSeriesServerIndex ?: -1
        val hiddenKeys = hiddenMergedSeriesCategoryKeys
        val (hidden, visible) = list.partition { "$serverIndex:${it.categoryId ?: NO_CATEGORY_ID}" in hiddenKeys }
        val visibleRows = visible.map {
            CategoryEntity(
                categoryId = "$serverIndex:${it.categoryId ?: NO_CATEGORY_ID}",
                categoryName = "${it.categoryName ?: "Uncategorized"}${LibraryGroups.count(it.seriesCount)}",
                parentId = 0,
                type = "merged_series_category"
            )
        }
        val hiddenRows = if (showingHiddenSeriesCategories) hidden.map {
            CategoryEntity(
                categoryId = "$serverIndex:${it.categoryId ?: NO_CATEGORY_ID}",
                categoryName = "${it.categoryName ?: "Uncategorized"}${LibraryGroups.count(it.seriesCount)}",
                parentId = 0,
                type = "merged_series_category"
            )
        } else emptyList()
        val toggleRow = if (hidden.isNotEmpty()) listOf(
            CategoryEntity(
                categoryId = SHOW_HIDDEN_CATEGORIES_SENTINEL,
                categoryName = if (showingHiddenSeriesCategories) "▲ Hide Hidden Categories" else "👁 Show Hidden Categories (${hidden.size})",
                parentId = 0,
                type = "merged_series_category"
            )
        ) else emptyList()
        return visibleRows + toggleRow + hiddenRows
    }

    // Tapping a merged channel now behaves like every other channel list: starts in the mini
    // player first, and only goes fullscreen if the mini player itself or its fullscreen
    // button is tapped next. currentMiniUrl/Title/StreamId/IsVod are plain generic fields (not
    // tied to ChannelEntity), and the existing miniPlayerView/btnFullscreen click listeners
    // already just read those fields — so setting them here is all that's needed for both to
    // work correctly with zero extra wiring.
    private fun playMergedChannel(channel: com.iptvapp.data.local.entities.MergedChannelEntity, quiet: Boolean = false) {
        if (!quiet) stopMiniListening(resumeVideo = false)
        miniWanted = !quiet
        miniPlayJob?.cancel()
        miniWaiter.end()
        freshMini()
        miniPlayJob = lifecycleScope.launch {
            try {
                val url = viewModel.getMergedLiveStreamUrl(channel.serverIndex, channel.streamId)
                val quiet = quiet && !phoneStartsLive
                if (!quiet) miniWanted = true
                android.util.Log.d("MergedChannels", "playMergedChannel: serverIndex=${channel.serverIndex} streamId=${channel.streamId} resolvedUrl=${com.iptvapp.util.LogSanitizer.redactCredentials(url)}")
                val title = "${channel.name} · ${channel.serverNickname}"
                // streamId = -1: no DB-backed identity for this channel (it lives only in the
                // merged_channels cache, not the primary server's channels table) — same
                // convention already used by the external-player-fallback path.
                currentMiniUrl = url
                currentMiniTitle = title
                currentMiniStreamId = -1
                currentMiniServerIndex = channel.serverIndex
                currentMiniMergedStreamId = channel.streamId
                currentMiniIsVod = false
                // Lets the Favorites tab's scroll-to-current-channel work for merged channels
                // too, the same way it already does for primary ones — this was only ever set
                // when playing FROM the Favorites list itself, so playing a merged channel from
                // Providers/Guide/anywhere else left Favorites unable to find it afterward.
                currentMiniCombinedFavoriteId = "${channel.serverIndex}:${channel.streamId}"
                combinedFavoriteAdapter.setCurrentlyPlayingId(currentMiniCombinedFavoriteId)
                mergedChannelAdapter.setCurrentlyPlayingKey("${channel.serverIndex}:${channel.streamId}")
                liveChannelAdapter.setCurrentlyPlayingId(currentMiniCombinedFavoriteId)
                // Persisted (DataStore, survives process death) — same cold-boot-routing
                // reasoning as playInMiniPlayer's setLastPlayedChannel call.
                lifecycleScope.launch { prefs.setLastPlayedChannel(channel.serverIndex, channel.streamId) }
                binding.tvMiniChannelName.text = title
                binding.tvPipChannelName?.text = title
                // Drop the previous channel's show right away; the merged guide lookup refills it.
                binding.tvMiniEpg.text = ""
                binding.tvHeroDescription?.visibility = View.GONE
                binding.miniEpgProgress?.visibility = View.GONE
                startMergedEpgRefreshLoop(channel.serverIndex, channel.streamId)
                if (!channel.streamIcon.isNullOrBlank()) {
                    binding.ivHeroChannelLogo?.visibility = View.VISIBLE
                    com.bumptech.glide.Glide.with(this@HomeActivity)
                        .load(channel.streamIcon)
                        .placeholder(com.iptvapp.R.drawable.ph_channel)
                        .error(com.iptvapp.R.drawable.ph_channel)
                        .into(binding.ivHeroChannelLogo!!)
                } else {
                    binding.ivHeroChannelLogo?.visibility = View.GONE
                }
                binding.btnHeroWatch?.setOnClickListener {
                    val currentPos = miniPlayer?.currentPosition ?: 0L
                    openPlayer(
                        currentMiniUrl, currentMiniTitle, currentMiniStreamId, isVod = currentMiniIsVod, resumeMs = currentPos,
                        serverIndex = currentMiniServerIndex, mergedStreamId = currentMiniMergedStreamId
                    )
                }
                if (!quiet) miniPlayer?.let {
                    it.setMediaItem(MediaItem.fromUri(url))
                    it.prepare()
                    it.playWhenReady = true
                }
                phone?.placePlayer()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Toast.makeText(this@HomeActivity, "Couldn't load this channel — tap Refresh and try again", Toast.LENGTH_SHORT).show()
            }
        }
    }

    // Favorites used to require picking "All Favorites"/"Unsorted"/a named folder first
    // (folders assigned manually via long-press "Move to Folder") before seeing any channels
    // — every favorite not manually filed landed in "Unsorted". Replaced with genre chips
    // (GenreClassifier keyword match): every favorite — primary-server or any other configured
    // provider (Providers tab) — is auto-classified by its OWN category name and shown together
    // here, tagged with its server name when it isn't the primary. Combining the two sources
    // means favOrder-based drag-reorder no longer applies (meaningless across servers) — this
    // tab is browse/play only now, same as the Providers tab always was for merged channels.
    // Shared by the 60s auto-refresh loop (showFavorites) and the pull-to-refresh gesture
    // (swipeRefreshChannels) — see HomeViewModel.loadWhatsOnNow's kdoc for why merged-provider
    // favorites aren't included in the strip.
    // On a true cold boot, combinedFavorites' StateFlow hasn't received its first real emission
    // yet — .value is still the empty initial default at this point, so a synchronous read here
    // populated the strip with nothing and nothing ever re-triggered it until some other tab
    // switch happened to call this again. Suspends for a real snapshot (same one the channel
    // list itself already awaits below) instead of reading whatever's there right now.
    private suspend fun refreshFavoritesEpg() {
        val current = viewModel.getCombinedFavoritesSnapshot()
        viewModel.loadWhatsOnNow(current.filterIsInstance<CombinedFavorite.Primary>().map { it.channel })
        val filtered = genreFilterFavorites(current)
        viewModel.loadEpgForChannels(filtered.mapNotNull { (it as? CombinedFavorite.Primary)?.channel })
        viewModel.loadEpgForMergedChannels(filtered.mapNotNull { (it as? CombinedFavorite.Merged)?.channel })
    }

    private fun showFavorites() {
        activeFavoriteGenre = null
        activeFavoriteFolder = null
        landscapeShowChannelsMode()
        setGenreFilterVisible(true)
        binding.rvCategories.visibility = View.GONE
        binding.rvChannels.adapter = combinedFavoriteAdapter
        viewModel.selectFavoriteFolderView(null)
        // Moved in here (rather than left to each call site to remember) since several entry
        // points into this tab — cold boot, returning from PlayerActivity — were calling
        // showFavorites() directly without ever pairing it with a health check, leaving the
        // health dots permanently unpopulated (GONE, not just gray) on those paths.
        viewModel.checkFavoritesHealth()
        viewModel.checkMergedFavoritesHealth()
        pendingScrollToCurrent = true
        // Refreshes both the What's On Now strip AND the full list's own "NOW: X • NEXT: Y" row
        // text together — previously only the strip auto-refreshed every 60s; the list's own EPG
        // text was left stale (only ever reloaded when combinedFavorites itself re-emitted, e.g.
        // switching back to this tab) until explicitly asked to keep both in sync. Primary
        // favorites only — see HomeViewModel.loadWhatsOnNow's kdoc for why merged-provider
        // favorites aren't included in the strip (no equivalent EPG fetch path exists for them
        // yet) — loadEpgForMergedChannels below still covers the list rows for those, unchanged.
        lifecycleScope.launch { refreshFavoritesEpg() }
        whatsOnNowRefreshJob?.cancel()
        whatsOnNowRefreshJob = lifecycleScope.launch {
            while (true) {
                delay(60_000)
                if (binding.tabLayout.selectedTabPosition != TAB_FAVORITES) break
                // Not while the app is in the background: this loop outlives onStop.
                if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) refreshFavoritesEpg()
            }
        }
        lifecycleScope.launch {
            val favorites = viewModel.getCombinedFavoritesSnapshot()
            if (!pendingScrollToCurrent) return@launch
            updateFavoriteGenreChips(favorites)
            combinedFavoriteAdapter.submitList(genreFilterFavorites(favorites))
            pendingScrollToCurrent = false
            if (binding.tabLayout.selectedTabPosition != TAB_FAVORITES) return@launch
            currentMiniCombinedFavoriteId?.let { scrollFavoritesToCombinedId(it) }
        }
    }

    // Folder chips (existing Favorite Folders — see FavoriteFolderEntity kdoc) and genre chips are
    // mutually exclusive filters — activeFavoriteFolder takes priority when set, since selecting
    // a folder chip clears activeFavoriteGenre and vice versa (see buildFolderChip/
    // buildFavoriteGenreChip's click handlers).
    private var activeFavoriteFolder: Int? = null

    private fun genreFilterFavorites(favorites: List<CombinedFavorite>): List<CombinedFavorite> {
        activeFavoriteFolder?.let { folderId -> return favorites.filter { it.favoriteFolderId == folderId } }
        val genre = activeFavoriteGenre ?: return favorites
        // A favorite moved into a custom folder ("Add to Chip") is claimed exclusively by that
        // folder — it shouldn't keep showing under its built-in genre chip too, same "exclusive
        // membership" rule manualGenre (Pin to Genre) already follows. "All" is unaffected: it's
        // the one view where a folder-filed favorite is still supposed to be reachable.
        return favorites.filter { it.favoriteFolderId == null && GenreClassifier.matches(genre, it.categoryName, it.manualGenre) }
    }

    // Splices a reordered filtered subset back into its place in the full favorites list —
    // every position that held a member of reorderedSubset gets the next item from
    // reorderedSubset in turn (so their new relative order is preserved), every other position
    // keeps its original item untouched. On "All" (no filter active), reorderedSubset already
    // equals fullList's own items, so this is a no-op pass-through.
    private fun mergeReorderedSubsetIntoFullOrder(
        fullList: List<CombinedFavorite>,
        reorderedSubset: List<CombinedFavorite>
    ): List<CombinedFavorite> {
        val subsetIds = reorderedSubset.map { it.id }.toSet()
        val replacement = reorderedSubset.iterator()
        return fullList.map { if (it.id in subsetIds) replacement.next() else it }
    }

    // foldersOverride lets a caller that just created/deleted a folder pass the fresh list
    // directly, instead of reading viewModel.favoriteFolders.value — that StateFlow is backed by
    // a Room Flow collector running on a separate coroutine, so right after
    // createFavoriteFolderAndGetId returns there's no guarantee it's already re-emitted with the
    // new folder included. Reading it immediately after insert was a real race that made a newly
    // created chip not show up until something else (e.g. tapping another chip) happened to
    // trigger a later, now-caught-up re-render.
    private fun updateFavoriteGenreChips(favorites: List<CombinedFavorite>, foldersOverride: List<com.iptvapp.data.local.entities.FavoriteFolderEntity>? = null) {
        // A favorite with no category at all (null categoryName) still needs to count toward
        // "does anything not fit a known genre" — mapNotNull alone would silently drop it from
        // consideration and the Other chip would never appear despite it belonging there. See
        // GenreClassifier.matches's OTHER case for how the actual filter step already treats null
        // as automatically "unmatched." Favorites already claimed by a custom folder are excluded
        // here too — otherwise a genre chip could keep showing (empty, once tapped) after every
        // favorite that used to match it got moved into a folder.
        val genreEligible = favorites.filter { it.favoriteFolderId == null }
        val favCategoryNames = genreEligible.map { it.categoryName ?: "" }
        val detected = GenreClassifier.detectGenres(favCategoryNames, genreEligible.map { it.manualGenre })
        val horizontalContainer = binding.genreChipContainer
        val verticalContainer = binding.root.findViewById<android.widget.LinearLayout?>(R.id.genreChipContainerVertical)
        horizontalContainer?.removeAllViews()
        verticalContainer?.removeAllViews()
        val folders = foldersOverride ?: viewModel.favoriteFolders.value
        // Genre chips + folder chips + "+ New Folder" — folders always show (even with zero of
        // them, so the "+" to create the first one is always reachable), unlike genre chips which
        // hide entirely when there's nothing to distinguish (detected.size <= 1).
        if (detected.size <= 1 && folders.isEmpty()) {
            setGenreFilterVisible(false)
            return
        }
        setGenreFilterVisible(true)
        val selectedGenre = if (activeFavoriteFolder == null) (activeFavoriteGenre ?: "All") else null
        // Unsorted (GenreClassifier.OTHER) is rendered last, right before "+" — everything you
        // create yourself sits between the real keyword genres and the catch-all bucket, not
        // after it, per explicit request.
        if (detected.size > 1) {
            for (genre in detected) {
                if (genre == GenreClassifier.OTHER) continue
                val selected = (genre == selectedGenre)
                horizontalContainer?.addView(buildFavoriteGenreChip(genre, selected))
                verticalContainer?.addView(buildFavoriteGenreChip(genre, selected, vertical = true))
            }
        }
        for (folder in folders) {
            val selected = folder.id == activeFavoriteFolder
            horizontalContainer?.addView(buildFolderChip(folder, selected, vertical = false))
            verticalContainer?.addView(buildFolderChip(folder, selected, vertical = true))
        }
        if (GenreClassifier.OTHER in detected) {
            val selected = (GenreClassifier.OTHER == selectedGenre)
            horizontalContainer?.addView(buildFavoriteGenreChip(GenreClassifier.OTHER, selected))
            verticalContainer?.addView(buildFavoriteGenreChip(GenreClassifier.OTHER, selected, vertical = true))
        }
        horizontalContainer?.addView(buildNewFolderChip(vertical = false))
        verticalContainer?.addView(buildNewFolderChip(vertical = true))
    }

    // GenreClassifier.OTHER's internal key stays "Other" (matching/filtering keys off it
    // everywhere), only the displayed label changes — it's really the catch-all for favorites
    // that don't match any other keyword genre, which reads clearer as "Unsorted."
    private fun favoriteGenreLabel(genre: String) = if (genre == GenreClassifier.OTHER) "Unsorted" else genre

    private fun buildFavoriteGenreChip(genre: String, selected: Boolean, vertical: Boolean = false): View =
        buildGenreChipView(favoriteGenreLabel(genre), selected, vertical) {
            activeFavoriteGenre = if (genre == "All") null else genre
            activeFavoriteFolder = null
            lifecycleScope.launch {
                val favorites = viewModel.getCombinedFavoritesSnapshot()
                updateFavoriteGenreChips(favorites)
                combinedFavoriteAdapter.submitList(genreFilterFavorites(favorites))
            }
        }

    // A Favorite Folder shown as its own chip — tapping filters to just that folder's channels,
    // same as tapping a genre chip. Channels are assigned to a folder via the existing "Add to
    // Chip" long-press action (showAddToChipDialog), which reuses the pre-existing folder-picker
    // (showMoveToFolderDialog) rather than a new assignment UI. Long-pressing the CHIP itself
    // (not a channel) instead offers to delete the chip/folder entirely.
    private fun buildFolderChip(folder: com.iptvapp.data.local.entities.FavoriteFolderEntity, selected: Boolean, vertical: Boolean): View {
        val chip = buildGenreChipView(folder.name, selected, vertical) {
            activeFavoriteGenre = null
            activeFavoriteFolder = folder.id
            lifecycleScope.launch {
                val favorites = viewModel.getCombinedFavoritesSnapshot()
                updateFavoriteGenreChips(favorites)
                combinedFavoriteAdapter.submitList(genreFilterFavorites(favorites))
            }
        }
        chip.setOnLongClickListener {
            AlertDialog.Builder(this)
                .setTitle("Delete \"${folder.name}\"?")
                .setMessage("Channels in this chip go back to Unsorted — they stay in Favorites.")
                .setPositiveButton("Delete") { _, _ ->
                    if (activeFavoriteFolder == folder.id) activeFavoriteFolder = null
                    lifecycleScope.launch {
                        viewModel.deleteFavoriteFolderAndAwait(folder.id)
                        val favorites = viewModel.getCombinedFavoritesSnapshot()
                        updateFavoriteGenreChips(favorites)
                        combinedFavoriteAdapter.submitList(genreFilterFavorites(favorites))
                    }
                }
                .setNegativeButton("Cancel", null)
                .show()
            true
        }
        return chip
    }

    // Permanent "+" chip at the end of the row — tapping prompts for a name and creates a new
    // Favorite Folder, which immediately shows up as its own chip alongside the others.
    private fun buildNewFolderChip(vertical: Boolean): View =
        buildGenreChipView("+", selected = false, vertical) {
            val et = EditText(this).apply { hint = "Chip name" }
            AlertDialog.Builder(this)
                .setTitle("New Chip")
                .setView(et)
                .setPositiveButton("Create") { _, _ ->
                    val name = et.text.toString().trim()
                    if (name.isNotEmpty()) {
                        lifecycleScope.launch {
                            val newId = viewModel.createFavoriteFolderAndGetId(name)
                            activeFavoriteGenre = null
                            activeFavoriteFolder = newId
                            // viewModel.favoriteFolders is a StateFlow fed by a separate collector
                            // coroutine — right after insert there's no guarantee it's already
                            // re-emitted with the new folder, which is exactly what made a newly
                            // created chip not appear until something else re-rendered the row
                            // later. Wait for the Flow to actually catch up instead of racing it.
                            val freshFolders = viewModel.awaitFavoriteFoldersContaining(newId)
                            val favorites = viewModel.getCombinedFavoritesSnapshot()
                            updateFavoriteGenreChips(favorites, foldersOverride = freshFolders)
                            combinedFavoriteAdapter.submitList(genreFilterFavorites(favorites))
                        }
                    }
                }
                .setNegativeButton("Cancel", null)
                .show()
        }

    private fun scrollFavoritesToStreamId(streamId: Int) = scrollFavoritesToCombinedId("primary:$streamId")

    private fun scrollFavoritesToCombinedId(id: String) {
        binding.rvChannels.post {
            val pos = combinedFavoriteAdapter.currentList.indexOfFirst { it.id == id }
            if (pos >= 0) {
                (binding.rvChannels.layoutManager as? LinearLayoutManager)
                    ?.scrollToPositionWithOffset(pos, 0)
            }
        }
    }

    // Companion to scrollFavoritesToCombinedId above, for the strip itself — tapping a card near
    // either edge of the horizontal strip could leave it partially clipped by the strip's own
    // bounds even though the Favorites list below scrolled to show it fine. smoothScrollToPosition
    // (not scrollToPositionWithOffset like the Favorites list) since this row is short enough that
    // an animated scroll reads as a deliberate "here's your selection" cue rather than a jarring
    // jump, and there's no meaningful "offset" concept for a horizontal strip the way there is for
    // the taller vertical Favorites list.
    private fun scrollWhatsOnNowToStreamId(streamId: Int) {
        binding.rvWhatsOnNow?.post {
            val pos = whatsOnNowAdapter.currentList.indexOfFirst { it.channel.streamId == streamId }
            if (pos >= 0) binding.rvWhatsOnNow?.smoothScrollToPosition(pos)
        }
    }

    private fun submitCategories(list: List<com.iptvapp.data.local.entities.CategoryEntity>) {
        categoryAdapter.submitList(list)
        resizeCategoriesColumnToContent(list)
    }

    // Landscape's categories column used to always take a fixed proportional share of the
    // screen (layout_weight) regardless of how short the category names actually were,
    // wasting horizontal space that could go to the channel list/mini player instead. This
    // shrinks it to fit the longest visible category name (matching item_category.xml's
    // 13sp text + 12dp horizontal padding on each side), within sane min/max bounds.
    private fun resizeCategoriesColumnToContent(categories: List<com.iptvapp.data.local.entities.CategoryEntity>) {
        val col = binding.root.findViewById<View?>(R.id.categoriesColumn) ?: return
        val params = col.layoutParams as? android.widget.LinearLayout.LayoutParams ?: return
        if (categories.isEmpty()) return
        val density = resources.displayMetrics.density
        val paint = android.graphics.Paint().apply {
            textSize = 13f * resources.displayMetrics.scaledDensity
        }
        val maxTextWidth = categories.maxOf { paint.measureText(it.categoryName ?: "") }
        val horizontalPadding = 24 * density // 12dp each side, from item_category.xml
        val starIconAllowance = 24 * density // 18dp icon + 6dp margin, shown for favorites
        val newWidth = (maxTextWidth + horizontalPadding + starIconAllowance).toInt()
            .coerceIn((120 * density).toInt(), (320 * density).toInt())
        if (params.width != newWidth) {
            params.width = newWidth
            params.weight = 0f
            col.layoutParams = params
        }
    }

    // ── Smart Home ──────────────────────────────────────────────────────────
    // The HOME tab: the Smart Home rows in the main list (rvChannels), as Guide puts its own
    // there, with the live channel in the mini player.

    @Inject lateinit var smartHome: com.iptvapp.data.home.SmartHome
    private var homeRefreshJob: kotlinx.coroutines.Job? = null
    private val homeAdapter by lazy {
        SmartHomeAdapter(onClick = { card -> homeHitUi.open(card.hit) }, onCustomize = { HomeCustomizeActivity.open(this, tv = false) },
            onLongClick = { row, card -> TopFavoritesMenu.showForCard(this, prefs, tv = false, row, card) { refreshHome() } },
            initialDensity = prefs.cardDensityNow())
    }
    private val homeHitUi by lazy {
        com.iptvapp.ui.search.SearchHitUi(this, repository,
            playChannel = { channel, merged ->
                if (phone != null) {
                    watchFull(channel, merged)
                } else if (channel != null) {
                    lifecycleScope.launch {
                        playInMiniPlayer(channel)
                        viewModel.markChannelWatched(channel.streamId)
                        viewModel.setCurrentlyPlaying(channel.streamId)
                    }
                } else if (merged != null) {
                    playMergedChannel(merged)
                }
            },
            playReplay = { replay ->
                if (replay.serverIndex == -1) {
                    openPlayer(
                        replay.url, replay.title, replay.streamId,
                        catchupStartSec = replay.startSec,
                        catchupDurationMin = replay.durationMin,
                        catchupChannelName = replay.channelName
                    )
                } else {
                    openPlayer(
                        replay.url, replay.title, -1,
                        serverIndex = replay.serverIndex, mergedStreamId = replay.streamId,
                        catchupStartSec = replay.startSec,
                        catchupDurationMin = replay.durationMin,
                        catchupChannelName = replay.channelName
                    )
                }
            })
    }

    // The Cinematic interface: the same rows, with the title to carry on with on top (CineRows).
    private val cinematic by lazy { com.iptvapp.util.AccessibilityContextWrapper.isCinematic(this) }
    // … and on a phone in the hand its own frame around everything here (CinePhoneHome).
    private val cinePhone by lazy { com.iptvapp.ui.cinematic.CinePhone.on(this) }
    internal var phone: CinePhoneHome? = null
        private set
    private val cineRows: com.iptvapp.ui.cinematic.CineRows by lazy {
        com.iptvapp.ui.cinematic.CineRows(this, cineHost, ownPicture = true) { binding.rvChannels.width }.also { styleCineRows(it) }
    }
    private val homeListAdapter: androidx.recyclerview.widget.RecyclerView.Adapter<*> get() = if (cinematic) cineRows else homeAdapter

    private fun styleCineRows(rows: com.iptvapp.ui.cinematic.CineRows) =
        rows.style(com.iptvapp.ui.cinematic.CineStyle(this, prefs.baseThemeNow(), com.iptvapp.util.RackAccent.now(prefs)), prefs.cardDensityNow())

    private fun submitHomeRows(rows: List<com.iptvapp.data.home.HomeRow>) {
        if (rows.isNotEmpty()) com.iptvapp.util.OpenTimes.homeShown(this)
        if (cinematic) cineRows.submit(com.iptvapp.ui.cinematic.CineHomeModel.build(rows)) else homeAdapter.submitList(rows)
    }

    private val cineHost: com.iptvapp.ui.cinematic.CineRows.Host = object : com.iptvapp.ui.cinematic.CineRows.Host {
        private var resumeJob: kotlinx.coroutines.Job? = null

        override fun resume(card: com.iptvapp.data.home.HomeCard) {
            if (resumeJob?.isActive == true) return
            resumeJob = lifecycleScope.launch {
                val intent = try {
                    kotlinx.coroutines.withTimeoutOrNull(15_000L) { com.iptvapp.ui.cinematic.ResumeLaunch.intent(this@HomeActivity, repository, card) }
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    null
                }
                cineRows.resumeReady()
                // Another tab or app while the provider was answering: nothing opens over it.
                if (binding.tabLayout.selectedTabPosition != TAB_HOME || !lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) return@launch
                if (intent != null) startActivity(intent) else homeHitUi.open(card.hit)
            }
        }
        override fun open(card: com.iptvapp.data.home.HomeCard) { homeHitUi.open(card.hit) }
        override fun cardMenu(row: com.iptvapp.data.home.HomeRow, card: com.iptvapp.data.home.HomeCard) {
            TopFavoritesMenu.showForCard(this@HomeActivity, prefs, tv = false, row, card) { refreshHome() }
        }
        override fun guide() { openGuide() }
        override fun customize() { HomeCustomizeActivity.open(this@HomeActivity, tv = false) }
        override fun backdrop(card: com.iptvapp.data.home.HomeCard, ready: (String) -> Unit) {
            lifecycleScope.launch {
                try {
                    val program = card.line?.takeIf { card.hit is com.iptvapp.data.search.SearchHit.Channel }
                    if (program != null) phoneHost.art(program)?.let { it.wide ?: it.poster }?.let(ready)
                    else com.iptvapp.ui.cinematic.CineArt.backdrop(repository, card.hit)?.let(ready)
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                }
            }
        }
    }

    private fun showHome() {
        landscapeShowChannelsMode()
        setGenreFilterVisible(false)
        binding.rvCategories.visibility = View.GONE
        binding.rvChannels.adapter = homeListAdapter
        phone?.entered(TAB_HOME)
        refreshHome()
    }

    /** Fills the rows now, then again every minute while HOME is the tab (On Now moves on). */
    private fun refreshHome() {
        homeRefreshJob?.cancel()
        homeRefreshJob = lifecycleScope.launch {
            while (binding.tabLayout.selectedTabPosition == TAB_HOME) {
                // The same bounded guide top-up Favorites uses. A channel is fetched only when
                // its stored guide is missing or about to run out, and not again for 30 minutes.
                try {
                    val (primary, others) = smartHome.guideChannels()
                    viewModel.loadEpgForChannels(primary)
                    viewModel.loadEpgForMergedChannels(others)
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                }
                val layout = try { smartHome.layout(tv = false) } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    com.iptvapp.data.home.HomeLayout.default()
                }
                val rows = try { smartHome.rows(layout = layout) } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    emptyList()
                }
                if (binding.tabLayout.selectedTabPosition != TAB_HOME) break
                submitHomeRows(rows)
                // New Episodes asks providers: it joins the rows when it has an answer.
                val fresh = try { smartHome.newEpisodes(layout = layout) } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    null
                }
                if (binding.tabLayout.selectedTabPosition != TAB_HOME) break
                if (fresh != null) submitHomeRows(smartHome.withRow(rows, fresh))
                kotlinx.coroutines.delay(60_000L)
            }
        }
    }

    private fun showGuide() {
        landscapeShowChannelsMode()
        setGenreFilterVisible(false)
        binding.rvCategories.visibility = View.GONE
        binding.rvChannels.adapter = guideAdapter
        viewModel.loadGuide()
        binding.guideModeRow?.visibility = View.VISIBLE
        binding.btnTimelineViewRow?.setOnClickListener { openGuide() }
        // Sports Now returns the same result as the guide grid, so timelineLauncher tunes the pick.
        binding.btnSportsRow?.setOnClickListener {
            timelineLauncher.launch(Intent(this, com.iptvapp.ui.guide.SportsActivity::class.java))
        }
        // Movie Channels plays its pick itself.
        binding.btnMovieChannelsRow?.setOnClickListener {
            startActivity(com.iptvapp.ui.moviechannels.MovieChannelsActivity.openIntent(this))
        }
        binding.btnGuideRefreshRow?.setOnClickListener {
            Toast.makeText(this, "Refreshing guide…", Toast.LENGTH_SHORT).show()
            viewModel.loadGuide(forceRefresh = true)
        }
    }

    /** Cross-device live-TV handoff prompt — "Continue watching [channel] from your [device]?"
     * See PlaybackHandoffManager kdoc for the pairing model (reuses the existing favorites-sync
     * pairing, no separate setup). Silently no-ops if unpaired or no fresh session — the whole
     * point is this never demands attention when there's nothing to offer. */
    private fun checkPlaybackHandoff() {
        lifecycleScope.launch {
            val session = playbackHandoffManager.checkPartnerSession() ?: return@launch
            AlertDialog.Builder(this@HomeActivity)
                .setTitle("Continue Watching?")
                .setMessage("\"${session.title}\" is playing on ${session.deviceName}")
                .setPositiveButton("Watch Here") { _, _ ->
                    lifecycleScope.launch {
                        val url = try {
                            if (session.serverIndex != -1)
                                viewModel.getMergedLiveStreamUrl(session.serverIndex, session.streamId)
                            else viewModel.getLiveStreamUrl(session.streamId)
                        } catch (_: Exception) { null } ?: return@launch
                        openPlayer(
                            url, session.title, session.streamId,
                            serverIndex = session.serverIndex,
                            mergedStreamId = if (session.serverIndex != -1) session.mergedStreamId else -1
                        )
                    }
                }
                .setNegativeButton("Dismiss", null)
                .show()
        }
    }

    // ── A phone in Cinematic (CinePhoneHome) ──

    /** The viewer started the channel in the mini player. Always so outside Cinematic on a phone. */
    private var miniWanted = true
    /** MKTV opened on Live TV because Personalize MKTV says so: that start is the viewer's own. */
    private var phoneStartsLive = false
    /** PlayerActivity.opened when this screen went away. */
    private var leftForPlayer = -1

    private fun phoneStarts(wanted: Int): Int {
        // Easy Mode's buttons and links open one place; Back leaves from there.
        val tab = if (wanted == TAB_GUIDE && !com.iptvapp.data.easy.EasyMode.isOn(this)) TAB_HOME else wanted
        viewModel.phoneState.startTab = tab
        phoneStartsLive = tab == TAB_LIVE || tab == TAB_FAVORITES || tab == TAB_CATEGORIES || tab == TAB_PROVIDERS
        if (phoneStartsLive && currentMiniUrl.isNotEmpty() && !miniWanted) phoneHost.playHere()
        if (tab != wanted) openGuide()
        return tab
    }

    /** A channel full screen, at once. */
    private fun watchFull(channel: ChannelEntity?, merged: com.iptvapp.data.local.entities.MergedChannelEntity?) {
        lifecycleScope.launch {
            try {
                if (channel != null) {
                    val ch = reliableCopyOrSelf(channel)
                    viewModel.markChannelWatched(ch.streamId)
                    openPlayer(viewModel.getLiveStreamUrl(ch.streamId), ch.name, ch.streamId, zapFromStreamId = channel.streamId)
                } else if (merged != null) {
                    openPlayer(viewModel.getMergedLiveStreamUrl(merged.serverIndex, merged.streamId), "${merged.name} · ${merged.serverNickname}", -1,
                        serverIndex = merged.serverIndex, mergedStreamId = merged.streamId)
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                Toast.makeText(this@HomeActivity, "Couldn't load this channel", Toast.LENGTH_SHORT).show()
            }
        }
    }

    /** Back from full screen: that channel carries on small, wherever the viewer was. */
    private fun backFromFullScreen(result: androidx.activity.result.ActivityResult) {
        val data = result.data
        if (!openedLive || result.resultCode != Activity.RESULT_OK || data == null) return
        val server = data.getIntExtra("server_index", -1)
        val merged = data.getIntExtra("merged_stream_id", -1)
        val id = data.getIntExtra("stream_id", -1)
        if (server == -1 && id == -1 || server != -1 && merged == -1) return
        suppressMiniAutoResume = true
        lifecycleScope.launch {
            if (server != -1) viewModel.getMergedChannelByIndexAndId(server, merged)?.let { playMergedChannel(it) }
            else viewModel.getChannelById(id)?.let { playInMiniPlayer(it) }
        }
    }

    /** This screen is in front again: a channel the viewer had on carries on, nothing else starts. */
    private fun resumePhone() {
        // Something was watched full screen meanwhile (a movie, another channel): the old one stays off.
        if (leftForPlayer >= 0 && com.iptvapp.ui.player.PlayerActivity.opened != leftForPlayer) miniWanted = false
        leftForPlayer = com.iptvapp.ui.player.PlayerActivity.opened
        val state = miniPlayer?.playbackState
        if (!miniWanted) { phone?.placePlayer(); return }
        // Still running: the guide was only over it.
        if (currentMiniUrl.isEmpty() || state == Player.STATE_READY || state == Player.STATE_BUFFERING) return
        miniPlayer?.setMediaItem(androidx.media3.common.MediaItem.fromUri(currentMiniUrl))
        miniPlayer?.prepare()
        miniPlayer?.playWhenReady = true
    }

    /** What openPlayer last opened was a live channel, not a replay. */
    private var openedLive = false

    private var guideOver = false

    /** The full guide: over the channel that is playing, which goes on in its corner, or over Home. */
    private fun openGuide() {
        guideOver = phone != null && miniWanted && currentMiniUrl.isNotEmpty() && !currentMiniIsVod && miniPlayer?.playbackState.let { it != null && it != Player.STATE_IDLE }
        if (guideOver) com.iptvapp.ui.guide.GuidePreview.start(this)
        timelineLauncher.launch(Intent(this, if (guideOver) com.iptvapp.ui.guide.EpgTimelineOverActivity::class.java else com.iptvapp.ui.guide.EpgTimelineActivity::class.java))
    }

    private fun endGuideOver() {
        if (!guideOver) return
        guideOver = false
        com.iptvapp.ui.guide.GuidePreview.end(this)
    }

    override fun placePreview(bounds: android.graphics.Rect?) { phone?.preview(bounds) }
    override val previewChannel: Pair<Int, Int>
        get() = if (currentMiniServerIndex == -1) -1 to currentMiniStreamId else currentMiniServerIndex to currentMiniMergedStreamId

    internal val phoneHost: CinePhoneHome.Host = object : CinePhoneHome.Host {
        override val player get() = miniPlayer
        override val playing get() = miniWanted && currentMiniUrl.isNotEmpty() && !miniListening
        override val listening get() = miniListening
        override val channel: Pair<Int, Int>? get() = previewChannel.takeIf { currentMiniUrl.isNotEmpty() && it.second != -1 }

        override fun playHere() {
            if (currentMiniUrl.isEmpty()) return
            miniWanted = true
            val (server, id) = previewChannel
            lifecycleScope.launch {
                if (server == -1) viewModel.getChannelById(id)?.let {
                    playInMiniPlayer(it)
                    viewModel.markChannelWatched(it.streamId)
                } else viewModel.getMergedChannelByIndexAndId(server, id)?.let { playMergedChannel(it) }
            }
        }
        override fun stop() {
            miniWanted = false
            miniPlayJob?.cancel()
            miniWaiter.end()
            miniPlayer?.stop()
            miniPlayer?.clearMediaItems()
            binding.miniPlayerProgress.visibility = View.GONE
            phone?.placePlayer()
        }
        override fun fullScreen() = remoteFullscreen()
        override fun guide() = openGuide()
        override fun openCard(card: com.iptvapp.data.home.HomeCard) { homeHitUi.open(card.hit) }
        override fun playCard(card: com.iptvapp.data.home.HomeCard) {
            lifecycleScope.launch {
                val intent = try {
                    kotlinx.coroutines.withTimeoutOrNull(15_000L) { com.iptvapp.ui.cinematic.ResumeLaunch.intent(this@HomeActivity, repository, card) }
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    null
                }
                phoneRows?.resumeReady()
                if (!lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) return@launch
                if (intent != null) startActivity(intent) else homeHitUi.open(card.hit)
            }
        }
        override fun cardMenu(card: com.iptvapp.data.home.HomeCard) {
            val movie = (card.hit as? com.iptvapp.data.search.SearchHit.Movie)?.vod
            val series = (card.hit as? com.iptvapp.data.search.SearchHit.Series)?.series ?: (card.hit as? com.iptvapp.data.search.SearchHit.Episode)?.series?.series
            val favorite = movie?.isFavorite ?: series?.isFavorite ?: false
            val items = listOfNotNull(getString(R.string.cp_details), getString(if (favorite) R.string.cp_favorite_remove else R.string.cp_favorite_add),
                if (series != null) getString(R.string.cp_hide_series) else null)
            AlertDialog.Builder(this@HomeActivity).setTitle(com.iptvapp.ui.cinematic.CineHomeModel.titleOf(card)).setItems(items.toTypedArray()) { _, which ->
                when (which) {
                    0 -> homeHitUi.open(card.hit)
                    1 -> { movie?.let { viewModel.toggleVodFavorite(it) }; series?.let { viewModel.toggleSeriesFavorite(it) } }
                    2 -> series?.let { viewModel.bulkHideSeries(listOf(it.seriesId)) }
                }
            }.show()
        }
        override val insideProvider: Boolean get() = binding.rvCategories.visibility != View.VISIBLE || when (providersMode) {
            ProvidersMode.LIVE -> viewModel.selectedMergedServerIndex != null
            ProvidersMode.MOVIES -> viewModel.selectedMergedVodServerIndex != null
            ProvidersMode.SERIES -> viewModel.selectedMergedSeriesServerIndex != null
        }
        override fun outOfProvider() = stepBackProvidersOneLevel()
        override fun pickCategory(row: LiveCategoryRow) {
            viewModel.selectCombinedCategory(row)
            liveCategoryAdapter.setSelectedId(row.id)
            binding.rvChannels.scrollToPosition(0)
            phone?.showCategory(liveCategoryAdapter.currentList.indexOfFirst { it.id == row.id })
        }
        override suspend fun art(title: String): com.iptvapp.ui.cinematic.CineArt.Art? =
            // Kids: only the channel's logo, never a picture found by name.
            if (prefs.kidsSafeModeNow()) null
            else try { com.iptvapp.ui.cinematic.CineArt.forProgram(repository, db, title) } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                null
            }
        override fun rows(host: com.iptvapp.ui.cinematic.CineRows.Host) =
            com.iptvapp.ui.cinematic.CineRows(this@HomeActivity, host, ownPicture = true) { binding.rvChannels.width }.also { styleCineRows(it); phoneRows = it }

        override fun moreItems(style: com.iptvapp.ui.cinematic.CineStyle): CinePhoneHome.MoreItems {
            val p = phone
            fun tile(id: String, label: Int, icon: Int) = com.iptvapp.ui.cinematic.CinePhoneMore.Tile(id, label, icon)
            fun line(id: String, label: Int, detail: Int?, icon: Int) = com.iptvapp.ui.cinematic.CinePhoneMore.Line(id, getString(label), detail?.let(::getString), icon)
            val kids = prefs.kidsSafeModeNow()
            val household = com.iptvapp.data.profile.ProfileStore.showsWhoIsWatching(com.iptvapp.data.profile.ProfileStore.profilesNow(prefs).size)
            return CinePhoneHome.MoreItems(
                watch = listOfNotNull(
                    tile("tab:$TAB_FAVORITES", R.string.cp_favorites, R.drawable.ic_cp_star),
                    if (p?.isHidden(TAB_SERIES) == true) null else tile("tab:$TAB_SERIES", R.string.cp_series, R.drawable.ic_cp_series),
                    if (kids) null else tile("recordings", R.string.cp_recordings, R.drawable.ic_cp_record),
                    if (p?.isHidden(TAB_HISTORY) == true) null else tile("tab:$TAB_HISTORY", R.string.cp_history, R.drawable.ic_cp_history),
                    tile("moviechannels", R.string.cp_movie_channels, R.drawable.ic_cp_reel),
                    tile("mychannels", R.string.cp_my_channels, R.drawable.ic_cp_mychannels),
                    tile("sports", R.string.cp_sports, R.drawable.ic_cp_sports),
                    tile("tab:$TAB_GUIDE", R.string.cp_on_now, R.drawable.ic_cp_guide)),
                tools = listOf(
                    line("ask", R.string.cp_ask, R.string.cp_ask_detail, R.drawable.ic_cp_ask),
                    line("voice", R.string.cp_voice, R.string.cp_voice_detail, R.drawable.ic_mic),
                    line("multi", R.string.cp_multiview, R.string.cp_multiview_detail, R.drawable.ic_cp_multi),
                    line("remote", R.string.cp_remote, R.string.cp_remote_detail, R.drawable.ic_phone_remote),
                    line("refresh", R.string.cp_refresh_channels, null, R.drawable.ic_settings_refresh)),
                app = listOfNotNull(
                    if (household) line("profiles", R.string.cine_profiles, null, R.drawable.ic_cp_person) else null,
                    if (kids) null else line("personalize", R.string.cp_personalize, R.string.cp_personalize_detail, R.drawable.ic_cp_look),
                    if (kids) null else line("settings", R.string.cine_settings, R.string.cp_settings_detail, R.drawable.ic_cp_settings),
                    if (kids) null else line("help", R.string.cp_help, R.string.cp_help_detail, R.drawable.ic_settings_help)),
                status = {
                    val active = prefs.getExtraServersWithNick().getOrNull(prefs.activeServerIndex.first())
                    val name = active?.let { it.getOrElse(3) { "" }.ifEmpty { it.getOrElse(1) { "" } } } ?: prefs.serverNickname.first().ifEmpty { prefs.credentials.first().username }
                    val last = prefs.lastEpgRefreshTime.first()
                    val count = try { db.channelDao().getCount() } catch (_: Exception) { 0 }
                    getString(R.string.cp_provider_line, name, java.text.NumberFormat.getIntegerInstance().format(count.toLong()),
                        if (last <= 0L) getString(R.string.cp_never) else android.text.format.DateUtils.formatDateTime(this@HomeActivity, last,
                            if (android.text.format.DateUtils.isToday(last)) android.text.format.DateUtils.FORMAT_SHOW_TIME else android.text.format.DateUtils.FORMAT_SHOW_DATE or android.text.format.DateUtils.FORMAT_ABBREV_MONTH))
                })
        }

        // The hidden buttons Classic shows along the top do the work, so there is one way to do each.
        override fun pick(id: String) {
            when (id) {
                "recordings" -> startActivity(Intent(this@HomeActivity, com.iptvapp.ui.recordings.RecordingSchedulerActivity::class.java))
                "moviechannels" -> startActivity(com.iptvapp.ui.moviechannels.MovieChannelsActivity.openIntent(this@HomeActivity))
                "mychannels" -> startActivity(com.iptvapp.ui.moviechannels.CustomChannelsActivity.intent(this@HomeActivity))
                "sports" -> timelineLauncher.launch(Intent(this@HomeActivity, com.iptvapp.ui.guide.SportsActivity::class.java))
                "ask" -> binding.btnConcierge?.performClick()
                "voice" -> startVoiceTune()
                "multi" -> binding.btnMultiView?.performClick()
                "remote" -> binding.btnPhoneRemote?.performClick()
                "refresh" -> binding.btnRefresh?.performClick()
                "profiles" -> com.iptvapp.ui.profile.ProfileUi.showSwitcher(this@HomeActivity, prefs, profileSwitcher)
                "personalize" -> HomeCustomizeActivity.open(this@HomeActivity, tv = false)
                "settings" -> binding.btnMenu.performClick()
                "help" -> startActivity(Intent(this@HomeActivity, com.iptvapp.ui.support.FamilySupportActivity::class.java))
                else -> id.removePrefix("tab:").toIntOrNull()?.let { phone?.select(it, fromMore = true) }
            }
        }
    }
    private var phoneRows: com.iptvapp.ui.cinematic.CineRows? = null

    /** The phone remote's Full screen: opens the fullscreen player for whatever the mini player has. */
    fun remoteFullscreen() {
        if (currentMiniUrl.isEmpty()) return
        val currentPos = miniPlayer?.currentPosition ?: 0L
        openPlayer(
            currentMiniUrl, currentMiniTitle, currentMiniStreamId, isVod = currentMiniIsVod, resumeMs = currentPos,
            serverIndex = currentMiniServerIndex, mergedStreamId = currentMiniMergedStreamId
        )
    }

    private fun openPlayer(
        url: String, title: String, streamId: Int,
        streamIds: IntArray = viewModel.channels.value.map { it.streamId }.toIntArray(),
        isVod: Boolean = false, resumeMs: Long = 0L,
        serverIndex: Int = -1, mergedStreamId: Int = -1,
        catchupStartSec: Long = 0L, catchupDurationMin: Int = 0, catchupChannelName: String = "",
        zapFromStreamId: Int = -1
    ) {
        // Full screen takes the stream — in an external player (VLC, MX) too, which can't stop the
        // audio-only session itself.
        stopMiniListening(resumeVideo = false)
        if (externalPlayerChoice != "internal") {
            launchExternalPlayer(url, title, externalPlayerChoice, isVod)
            return
        }
        // Pressed again before the player is on screen: it is on its way. Another channel: that one instead.
        val now = android.os.SystemClock.elapsedRealtime()
        val live = !isVod && catchupDurationMin == 0
        if (live && now - playerOpenedAtMs < com.iptvapp.ui.player.StreamSlot.OPENS_WITHIN_MS) {
            if (url == playerOpenedUrl) return
            PlayerActivity.overtake(playerOpenedAtMs)
        }
        tabPositionBeforePlayer = binding.tabLayout.selectedTabPosition
        openedLive = live
        // A phone in Cinematic often has nothing playing here: then there is no stream to let go of first.
        val letGo = phone == null || miniPlayer?.playbackState.let { it != null && it != Player.STATE_IDLE }
        // Stop + clear the mini player so the server releases the stream slot
        // before PlayerActivity claims it — prevents concurrent-stream rejections.
        miniPlayer?.stop()
        miniPlayer?.clearMediaItems()
        openPlayerJob?.cancel()
        openPlayerJob = lifecycleScope.launch {
            // Live TV opens now, and waits there for the small player's stream to be gone (StreamSlot).
            if (live) { playerOpenedAtMs = now; playerOpenedUrl = url } else if (letGo) delay(1200)
            playerLauncher.launch(Intent(this@HomeActivity, PlayerActivity::class.java).apply {
                if (live) putExtra(com.iptvapp.ui.player.EXTRA_PRESSED_AT, now)
                putExtra("stream_url", url)
                putExtra("stream_title", title)
                putExtra("stream_id", streamId)
                putExtra("stream_ids", streamIds)
                com.iptvapp.ui.channel.ChannelNumberBadge.keysOf(binding.rvChannels.adapter, prefs.lcnModeNow())?.let {
                    putExtra(com.iptvapp.ui.channel.ChannelNumberBadge.EXTRA_SEQUENTIAL_TOKEN, com.iptvapp.ui.channel.ChannelNumberBadge.remember(it))
                }
                putExtra("is_vod", isVod)
                putExtra("resume_ms", resumeMs)
                putExtra("server_index", serverIndex)
                putExtra("merged_stream_id", mergedStreamId)
                putExtra(
                    "zap_from_stream_id",
                    if (zapFromStreamId != -1) zapFromStreamId
                    else miniSubstitution?.takeIf { it.first == streamId }?.second ?: -1
                )
                if (catchupDurationMin > 0) {
                    putExtra("catchup_start_sec", catchupStartSec)
                    putExtra("catchup_duration_min", catchupDurationMin)
                    putExtra("catchup_channel_name", catchupChannelName)
                }
            })
        }
    }

    private fun launchExternalPlayer(url: String, title: String, player: String, isVod: Boolean = false) {
        val base = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(android.net.Uri.parse(url), "video/*")
            putExtra("title", title)
        }
        val pkg = when (player) {
            "vlc"      -> "org.videolan.vlc"
            "mxplayer" -> "com.mxtech.videoplayer.ad"
            else       -> null
        }
        try {
            startActivity(if (pkg != null) Intent(base).setPackage(pkg) else base)
        } catch (e: android.content.ActivityNotFoundException) {
            if (pkg != null) {
                // Specific player not installed — fall back to built-in silently
                lifecycleScope.launch { prefs.setExternalPlayer("internal") }
                externalPlayerChoice = "internal"
                android.widget.Toast.makeText(this, "${player.uppercase()} not installed — using built-in player", android.widget.Toast.LENGTH_SHORT).show()
                openPlayer(url, title, -1, isVod = isVod)
            } else {
                android.widget.Toast.makeText(this, "No video player found", android.widget.Toast.LENGTH_SHORT).show()
            }
        }
    }

    /** Settings → Show Providers tab (off by default); the tab and its sidebar button are hidden while off. */
    private var providersTabShown = false

    /** Tabs switched off in Settings (Movies, Series, Watching, Providers): see HiddenTabs. */
    private val hiddenTabs by lazy { com.iptvapp.ui.home.HiddenTabs(binding.tabLayout) }

    private fun applyTabVisibility(index: Int, show: Boolean) {
        hiddenTabs.set(index, show)
        phone?.tabShown(index, show)
    }

    private fun reapplyHiddenTabs() = hiddenTabs.reapply()

    private fun observeTabVisibility() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                // These indices had drifted out of sync with the tab order after an earlier
                // reorder — hiding "Movies" was actually hiding GUIDE, "Series" hid HISTORY,
                // and "History" hid SERIES. The named constants keep them honest now.
                launch {
                    viewModel.showMovies.collect { show: Boolean ->
                        applyTabVisibility(TAB_MOVIES, show)
                        binding.root.findViewById<android.widget.Button?>(R.id.landBtnMovies)?.visibility = if (show) View.VISIBLE else View.GONE
                    }
                }
                launch {
                    viewModel.showSeries.collect { show: Boolean ->
                        applyTabVisibility(TAB_SERIES, show)
                        binding.root.findViewById<android.widget.Button?>(R.id.landBtnSeries)?.visibility = if (show) View.VISIBLE else View.GONE
                    }
                }
                launch {
                    viewModel.showWatching.collect { show: Boolean ->
                        applyTabVisibility(TAB_HISTORY, show)
                        binding.root.findViewById<android.widget.Button?>(R.id.landBtnWatching)?.visibility = if (show) View.VISIBLE else View.GONE
                    }
                }
                launch {
                    // Settings, off by default: the merged Providers tab is for more than one provider.
                    viewModel.showProviders.collect { show: Boolean ->
                        providersTabShown = show
                        applyTabVisibility(TAB_PROVIDERS, show)
                        // Landscape: the button and its refresh icon share one row; both go.
                        (binding.root.findViewById<android.widget.Button?>(R.id.landBtnProviders)?.parent as? View)?.visibility = if (show) View.VISIBLE else View.GONE
                        if (!show && binding.tabLayout.selectedTabPosition == TAB_PROVIDERS) binding.tabLayout.getTabAt(TAB_LIVE)?.select()
                    }
                }
            }
        }
    }

    private fun observeViewModel() {
        lifecycleScope.launch {
            viewModel.channelLoadError.collect { msg -> Toast.makeText(this@HomeActivity, msg, Toast.LENGTH_LONG).show() }
        }
        lifecycleScope.launch {
            viewModel.loading.collect { isLoading ->
                binding.progressBar.visibility = if (isLoading) View.VISIBLE else View.GONE
            }
        }
        lifecycleScope.launch {
            // A merged-provider refresh (cold-start auto-refresh, or the "Refreshing all
            // providers…" toast's underlying call) used to fail completely silently for every
            // call site except one specific Settings button — this surfaces the real reason
            // (bad/expired credentials, provider returning HTML instead of JSON, a timeout)
            // instead of leaving stale/empty merged channels with zero indication anything
            // went wrong.
            viewModel.lastMergedChannelsRefreshError.collect { error ->
                if (error != null) {
                    Toast.makeText(this@HomeActivity, "Provider refresh failed: $error", Toast.LENGTH_LONG).show()
                }
            }
        }
        lifecycleScope.launch {
            viewModel.syncProgress.collect { progress ->
                if (progress == null) {
                    binding.syncProgressContainer?.visibility = View.GONE
                } else {
                    val (text, percent) = progress
                    binding.syncProgressContainer?.visibility = View.VISIBLE
                    binding.tvSyncStatus?.text = text
                    binding.syncProgressBar?.progress = percent
                }
            }
        }
        lifecycleScope.launch {
            viewModel.groupHeadings.collect { liveCategoryAdapter.submitHeadings(it); categoryAdapter.submitHeadings(it) }
        }
        lifecycleScope.launch {
            viewModel.combinedLiveCategories.collect { rows ->
                if (binding.tabLayout.selectedTabPosition == TAB_LIVE) {
                    updateGenreChips(rows.map { row ->
                        row.category ?: com.iptvapp.data.local.entities.CategoryEntity(
                            categoryId = row.id, categoryName = row.mergedCategoryName ?: "", parentId = 0, type = "merged_category"
                        )
                    })
                    val filtered = genreFilterLiveRows(rows)
                    liveCategoryAdapter.submitList(filtered)
                    if (filtered.isNotEmpty() && !viewModel.hasSelectedCombinedCategory()) {
                        viewModel.selectCombinedCategory(filtered.first())
                        liveCategoryAdapter.setSelectedId(filtered.first().id)
                    }
                }
            }
        }
        lifecycleScope.launch {
            viewModel.combinedFavoriteLiveCategories.collect { favRows ->
                liveCategoryAdapter.submitFavoriteKeys(favRows.map { it.favoriteKey }.toSet())
                if (binding.tabLayout.selectedTabPosition == TAB_CATEGORIES) {
                    liveCategoryAdapter.submitList(favRows)
                    if (favRows.isNotEmpty()) {
                        viewModel.selectCombinedCategory(favRows.first())
                        liveCategoryAdapter.setSelectedId(favRows.first().id)
                    } else {
                        liveChannelAdapter.submitList(emptyList())
                    }
                }
            }
        }
        lifecycleScope.launch {
            viewModel.favoriteMergedCategoryKeys.collect { keys ->
                mergedFavoriteCategoryKeys = keys
                // categoryAdapter's own star rendering reads its internal favoriteCategoryIds
                // set (CategoryAdapter.submitFavoriteCategoryIds), separate from the sort-order
                // read of mergedFavoriteCategoryKeys just above — both need feeding or the
                // Providers tab's category stars go dark.
                categoryAdapter.submitFavoriteCategoryIds(keys)
                // If we're currently drilled into a merged server's category list, resort/
                // re-render it now so a newly (un)favorited category moves immediately instead
                // of waiting for the next unrelated recomposition.
                if (binding.tabLayout.selectedTabPosition == TAB_PROVIDERS && viewModel.selectedMergedServerIndex != null) {
                    categoryAdapter.submitList(mergedCategoriesToSynthetic(viewModel.mergedCategories.value))
                }
            }
        }
        lifecycleScope.launch {
            viewModel.hiddenMergedVodCategoryKeys.collect { keys ->
                hiddenMergedVodCategoryKeys = keys
                categoryAdapter.submitHiddenCategoryIds(keys)
                if (binding.tabLayout.selectedTabPosition == TAB_PROVIDERS && providersMode == ProvidersMode.MOVIES &&
                    viewModel.selectedMergedVodServerIndex != null) {
                    categoryAdapter.submitList(mergedVodCategoriesToSynthetic(viewModel.mergedVodCategories.value))
                }
            }
        }
        lifecycleScope.launch {
            viewModel.hiddenMergedSeriesCategoryKeys.collect { keys ->
                hiddenMergedSeriesCategoryKeys = keys
                categoryAdapter.submitHiddenCategoryIds(keys)
                if (binding.tabLayout.selectedTabPosition == TAB_PROVIDERS && providersMode == ProvidersMode.SERIES &&
                    viewModel.selectedMergedSeriesServerIndex != null) {
                    categoryAdapter.submitList(mergedSeriesCategoriesToSynthetic(viewModel.mergedSeriesCategories.value))
                }
            }
        }
        lifecycleScope.launch {
            // Live/Categories no longer feed channelAdapter (they use liveChannelAdapter/
            // combinedLiveChannels now) — this only still exists to keep EPG text loading for
            // whatever primary channels are in the currently-selected category.
            viewModel.channels.collect { list ->
                // Home tops up its own channels (favorites and recently watched). This list is
                // whichever live category was last opened, so loading it here used to leave
                // Home's On Now empty.
                if (binding.tabLayout.selectedTabPosition == TAB_FAVORITES ||
                    binding.tabLayout.selectedTabPosition == TAB_HOME
                ) return@collect
                viewModel.loadEpgForChannels(list)
            }
        }
        lifecycleScope.launch {
            viewModel.whatsOnNow.collect { entries ->
                if (binding.tabLayout.selectedTabPosition != TAB_FAVORITES) return@collect
                val visible = entries.isNotEmpty()
                binding.tvWhatsOnNowHeader?.visibility = if (visible) View.VISIBLE else View.GONE
                binding.rvWhatsOnNow?.visibility = if (visible) View.VISIBLE else View.GONE
                whatsOnNowAdapter.submitList(entries)
            }
        }
        lifecycleScope.launch {
            viewModel.combinedLiveChannels.collect { rows ->
                if (binding.tabLayout.selectedTabPosition != TAB_LIVE && binding.tabLayout.selectedTabPosition != TAB_CATEGORIES) return@collect
                liveChannelAdapter.submitList(rows)
                viewModel.loadEpgForMergedChannels(rows.mapNotNull { it.mergedChannel })
            }
        }
        lifecycleScope.launch {
            viewModel.combinedFavorites.collect { favorites ->
                // combinedFavorites is a live StateFlow collector that keeps running regardless
                // of which tab is showing — updateFavoriteGenreChips used to run unconditionally
                // above this guard, so any re-emission while on a DIFFERENT tab (e.g. Providers)
                // force-showed the genre chip row there even though nothing wired it up to do
                // anything useful in that context. Gate it behind the same tab check as
                // everything else in this collector.
                if (binding.tabLayout.selectedTabPosition != TAB_FAVORITES) return@collect
                // Reorder mode owns the adapter's on-screen order via its own workingList/
                // showDragHandles path (see CombinedFavoriteAdapter kdoc) — a submitList here
                // while that's active would diff against stale data and fight the drag, which is
                // exactly what caused rows to visibly vanish mid-drag and the order to look like
                // it "reset" after Done (this collector immediately re-submitting the pre-reorder
                // order it still had cached, before the DB write even lands).
                if (favoritesReorderMode) return@collect
                updateFavoriteGenreChips(favorites)
                val filtered = genreFilterFavorites(favorites)
                combinedFavoriteAdapter.submitList(filtered)
                viewModel.loadEpgForChannels(filtered.mapNotNull { (it as? CombinedFavorite.Primary)?.channel })
                viewModel.loadEpgForMergedChannels(filtered.mapNotNull { (it as? CombinedFavorite.Merged)?.channel })
                if (pendingScrollToCurrent && filtered.isNotEmpty()) {
                    // The currently-playing channel is only known once the mini player's
                    // async cold-start resume (loadLastWatchedChannel) sets it — which can
                    // land after this list first emits. Don't consume the flag on a miss;
                    // let the currentlyPlayingStreamId collector below finish the job.
                    val streamId = viewModel.currentlyPlayingStreamId.value
                    if (streamId >= 0) {
                        pendingScrollToCurrent = false
                        scrollFavoritesToStreamId(streamId)
                    }
                }
            }
        }
        var lastVodList: List<com.iptvapp.data.local.entities.VodEntity> = emptyList()
        lifecycleScope.launch {
            viewModel.vod.collect {
                lastVodList = it
                if (binding.tabLayout.selectedTabPosition == TAB_MOVIES) vodAdapter.submitVodList(viewModel.applyVodSort(it))
            }
        }
        lifecycleScope.launch {
            viewModel.vodSort.collect {
                if (binding.tabLayout.selectedTabPosition == TAB_MOVIES) vodAdapter.submitVodList(viewModel.applyVodSort(lastVodList))
            }
        }
        var lastSeriesList: List<com.iptvapp.data.local.entities.SeriesEntity> = emptyList()
        // The Groups chip of a server that loads by group, once it's known to be one.
        lifecycleScope.launch {
            kotlinx.coroutines.flow.combine(viewModel.loadsByGroup, viewModel.seriesGroups) { on, _ -> on }.collect {
                if (phone == null && binding.tabLayout.selectedTabPosition == TAB_SERIES) updateSeriesGenreChips(viewModel.series.value)
            }
        }
        lifecycleScope.launch {
            viewModel.series.collect {
                lastSeriesList = it
                if (phone == null && binding.tabLayout.selectedTabPosition == TAB_SERIES) {
                    updateSeriesGenreChips(it)
                    submitFilteredSeries(it)
                }
            }
        }
        lifecycleScope.launch {
            viewModel.seriesSort.collect {
                if (binding.tabLayout.selectedTabPosition == TAB_SERIES) submitFilteredSeries(lastSeriesList)
            }
        }
        lifecycleScope.launch {
            viewModel.guideRows.collect {
                guideAdapter.submitList(it)
            }
        }
        lifecycleScope.launch {
            viewModel.currentlyPlayingStreamId.collect { streamId ->
                channelAdapter.setCurrentlyPlayingStreamId(streamId)
                // A live primary channel takes over the combined highlight; streamId == -1 just
                // means "not a primary channel right now" (could be VOD, or nothing playing yet)
                // — don't clobber a merged channel's highlight in that case, since playing a
                // merged channel is exactly how currentMiniCombinedFavoriteId last got set.
                if (streamId >= 0) {
                    currentMiniCombinedFavoriteId = "primary:$streamId"
                    combinedFavoriteAdapter.setCurrentlyPlayingId(currentMiniCombinedFavoriteId)
                    mergedChannelAdapter.setCurrentlyPlayingKey(null)
                    liveChannelAdapter.setCurrentlyPlayingId(currentMiniCombinedFavoriteId)
                }
                if (pendingScrollToCurrent && streamId >= 0 && combinedFavoriteAdapter.currentList.isNotEmpty() &&
                    binding.tabLayout.selectedTabPosition == TAB_FAVORITES) {
                    pendingScrollToCurrent = false
                    scrollFavoritesToStreamId(streamId)
                }
            }
        }
        // combinedFavoriteAdapter's EPG/health maps are string-keyed ("primary:<id>" or
        // "<serverIndex>:<id>") to cover both sources at once — each collector below only owns
        // its half of the key space, so re-derive the union from both StateFlows' latest values
        // rather than trying to patch just the changed half in isolation.
        fun republishCombinedEpgText() {
            val merged = viewModel.channelEpgText.value.mapKeys { (id, _) -> "primary:$id" } +
                viewModel.mergedEpgText.value
            combinedFavoriteAdapter.submitEpgText(merged)
        }
        fun republishCombinedEpgNextText() {
            val merged = viewModel.channelEpgNextText.value.mapKeys { (id, _) -> "primary:$id" }
            combinedFavoriteAdapter.submitEpgNextText(merged)
        }
        fun republishCombinedHealth() {
            val merged = viewModel.channelHealth.value.mapKeys { (id, _) -> "primary:$id" } +
                viewModel.mergedHealth.value
            combinedFavoriteAdapter.submitHealth(merged)
        }
        // Same "primary:<id>" / "<serverIndex>:<id>" key-union pattern as combinedFavoriteAdapter
        // above, for the Live tab's own combined list.
        fun republishLiveEpgText() {
            val merged = viewModel.channelEpgText.value.mapKeys { (id, _) -> "primary:$id" } +
                viewModel.mergedEpgText.value
            liveChannelAdapter.submitEpgText(merged)
        }
        fun republishLiveEpgNextText() {
            val merged = viewModel.channelEpgNextText.value.mapKeys { (id, _) -> "primary:$id" }
            liveChannelAdapter.submitEpgNextText(merged)
        }
        fun republishLiveHealth() {
            val merged = viewModel.channelHealth.value.mapKeys { (id, _) -> "primary:$id" } +
                viewModel.mergedHealth.value
            liveChannelAdapter.submitHealth(merged)
        }
        lifecycleScope.launch {
            viewModel.channelEpgText.collect {
                channelAdapter.submitEpgText(it)
                republishCombinedEpgText()
                republishLiveEpgText()
            }
        }
        lifecycleScope.launch {
            viewModel.channelEpgProgress.collect {
                channelAdapter.submitEpgProgress(it)
            }
        }
        lifecycleScope.launch {
            viewModel.channelEpgNextText.collect {
                republishCombinedEpgNextText()
                republishLiveEpgNextText()
            }
        }
        lifecycleScope.launch {
            viewModel.vodCategories.collect {
                if (phone == null && binding.tabLayout.selectedTabPosition == TAB_MOVIES) {
                    updateVodGenreChips(it)
                    submitFilteredVodCategories(it)
                }
            }
        }
        lifecycleScope.launch {
            viewModel.watchHistoryVod.collect {
                if (phone == null && binding.tabLayout.selectedTabPosition == TAB_MOVIES) {
                    submitFilteredVodCategories(viewModel.vodCategories.value)
                }
            }
        }
        lifecycleScope.launch {
            viewModel.watchHistoryEpisodes.collect {
                if (phone == null && binding.tabLayout.selectedTabPosition == TAB_SERIES) {
                    updateSeriesGenreChips(lastSeriesList)
                    submitFilteredSeries(lastSeriesList)
                }
            }
        }
        // History tab (WatchingAdapter) — previously two separate collectors here, neither of
        // which actually rendered correctly: continueWatching pushed into vodAdapter, which was
        // never the adapter attached to rvChannels on this tab (showWatching() always set
        // channelAdapter), so it silently did nothing visible; recentChannels' own collector was
        // an empty no-op comment. One collector now keeps the tab live-updated while it's open,
        // reusing the same three-source snapshot showWatching() takes on entry.
        lifecycleScope.launch {
            combine(viewModel.recentChannels, viewModel.continueWatching, viewModel.inProgressSeries) { channels, vod, series ->
                Triple(channels, vod, series)
            }.collectLatest { (channels, vod, series) ->
                if (binding.tabLayout.selectedTabPosition == TAB_HISTORY) {
                    watchingAdapter.submitRows(channels, vod, series)
                }
            }
        }
        // The other providers' names can arrive after their list was opened (the first time always, for
        // movies and series): it was "★ Favorites" alone until tapped again.
        fun providersAt(mode: ProvidersMode) = binding.tabLayout.selectedTabPosition == TAB_PROVIDERS && providersMode == mode
        lifecycleScope.launch {
            viewModel.mergedServers.collect {
                if (providersAt(ProvidersMode.LIVE) && viewModel.selectedMergedServerIndex == null && !viewModel.isViewingMergedFavorites) categoryAdapter.submitList(mergedServersToSynthetic(it))
            }
        }
        lifecycleScope.launch {
            viewModel.mergedVodServers.collect {
                if (providersAt(ProvidersMode.MOVIES) && viewModel.selectedMergedVodServerIndex == null && !viewModel.isViewingMergedVodFavorites) categoryAdapter.submitList(mergedVodServersToSynthetic(it))
            }
        }
        lifecycleScope.launch {
            viewModel.mergedSeriesServers.collect {
                if (providersAt(ProvidersMode.SERIES) && viewModel.selectedMergedSeriesServerIndex == null && !viewModel.isViewingMergedSeriesFavorites) categoryAdapter.submitList(mergedSeriesServersToSynthetic(it))
            }
        }
        lifecycleScope.launch {
            viewModel.mergedChannels.collect { list ->
                if (binding.tabLayout.selectedTabPosition == TAB_PROVIDERS && providersMode == ProvidersMode.LIVE) {
                    mergedChannelAdapter.submitList(list)
                    viewModel.loadEpgForMergedChannels(list)
                }
            }
        }
        lifecycleScope.launch {
            viewModel.mergedVod.collect { list ->
                if (binding.tabLayout.selectedTabPosition == TAB_PROVIDERS && providersMode == ProvidersMode.MOVIES) {
                    mergedVodAdapter.submitVodList(list)
                }
            }
        }
        lifecycleScope.launch {
            viewModel.mergedSeries.collect { list ->
                if (binding.tabLayout.selectedTabPosition == TAB_PROVIDERS && providersMode == ProvidersMode.SERIES) {
                    mergedSeriesAdapter.submitSeriesList(list)
                }
            }
        }
        lifecycleScope.launch {
            viewModel.mergedEpgText.collect {
                mergedChannelAdapter.submitEpgText(it)
                republishCombinedEpgText()
            }
        }
        lifecycleScope.launch {
            viewModel.mergedHealth.collect {
                mergedChannelAdapter.submitHealth(it)
                republishCombinedHealth()
            }
        }
        lifecycleScope.launch {
            viewModel.channelHealth.collect {
                channelAdapter.submitHealth(it)
                republishCombinedHealth()
            }
        }
        lifecycleScope.launch {
            viewModel.externalPlayer.collect { externalPlayerChoice = it }
        }
        // Auto-play the most recent channel as soon as watch history is available.
        // This handles the case where getRecentChannel() returned null during initMiniPlayer
        // because the DB hadn't emitted yet (e.g. after a fresh channel sync).
        // currentMiniStreamId == -1 alone isn't enough to mean "nothing playing yet" — a
        // merged-provider channel legitimately uses -1 too (it has no row in the primary
        // channels table), so this used to stomp a cold-boot-restored merged channel with the
        // wrong primary one the moment recentChannels next emitted. Also require
        // currentMiniServerIndex == -1 (the merged-channel sentinel) so a merged channel
        // already resumed into the mini player is left alone.
        lifecycleScope.launch {
            viewModel.recentChannels.collect { channels ->
                if (currentMiniStreamId == -1 && currentMiniServerIndex == -1 && channels.isNotEmpty() && miniPlayer != null) {
                    playInMiniPlayer(channels.first(), quiet = phone != null && !phoneStartsLive)
                }
            }
        }
    }

    // Live tab's unified long-press menu (LiveChannelAdapter combines primary + every merged
    // provider into one list) — same bulk-select shape as showChannelActionsMenuDialog/
    // showMergedChannelActionsMenu, but sharing one selection set (bulkSelectedLiveIds) keyed
    // by LiveChannelRow.id so a bulk-favorite pass can mix primary and merged channels at once.
    private fun showLiveRowActionsMenu(row: LiveChannelRow) {
        val ch = row.channel
        val merged = row.mergedChannel
        val title = if (ch != null) ch.name else "${merged!!.name} · ${merged.serverNickname}"
        val options = mutableListOf(
            "📺 Play on TV",
            "Add to Favorites".let { if (row.isFavorite) "Remove from Favorites" else it },
            TopFavoritesMenu.label(row.serverIndex, row.streamId),
            if (bulkSelectedLiveIds.contains(row.id)) "Deselect (bulk)" else "Select (bulk add to favorites)"
        )
        if (ch != null) options.add("Hide Channel")
        options.add(ALL_SOURCES)
        if (bulkSelectLiveMode && bulkSelectedLiveIds.isNotEmpty()) {
            options.add(0, "✓ Hide ${bulkSelectedLiveIds.size} selected")
            options.add(0, "✓ Add ${bulkSelectedLiveIds.size} selected to favorites")
        }
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(title)
            .setItems(options.toTypedArray()) { _, i ->
                when (options[i]) {
                    "📺 Play on TV" -> flingLiveChannelToTv(row.name, row.serverIndex, row.streamId)
                    ALL_SOURCES -> com.iptvapp.ui.player.ChannelSourcesDialog.show(this, repository, row.name, smartChannels, currentFocus, row.serverIndex, row.streamId) { u, t, s, si, m -> openPlayer(u, t, s, serverIndex = si, mergedStreamId = m) }
                    TopFavoritesMenu.ADD, TopFavoritesMenu.REMOVE -> TopFavoritesMenu.toggle(this, prefs, row.serverIndex, row.streamId, row.name)
                    "Add to Favorites", "Remove from Favorites" -> {
                        viewModel.toggleLiveRowFavorite(row)
                        Toast.makeText(this, if (row.isFavorite) "Removed from favorites" else "Added to favorites", Toast.LENGTH_SHORT).show()
                    }
                    "Select (bulk add to favorites)" -> {
                        bulkSelectLiveMode = true
                        bulkSelectedLiveIds.add(row.id)
                        liveChannelAdapter.submitBulkSelection(bulkSelectedLiveIds.toSet())
                        updateBulkSelectUi()
                        Toast.makeText(this, "${bulkSelectedLiveIds.size} selected — tap more channels, or wait to add them", Toast.LENGTH_SHORT).show()
                        bulkSelectHandler.removeCallbacks(bulkSelectLiveIdleRunnable)
                        bulkSelectHandler.postDelayed(bulkSelectLiveIdleRunnable, 8000)
                    }
                    "Deselect (bulk)" -> {
                        bulkSelectedLiveIds.remove(row.id)
                        liveChannelAdapter.submitBulkSelection(bulkSelectedLiveIds.toSet())
                        updateBulkSelectUi()
                        if (bulkSelectedLiveIds.isEmpty()) {
                            bulkSelectLiveMode = false
                            bulkSelectHandler.removeCallbacks(bulkSelectLiveIdleRunnable)
                        }
                    }
                    "Hide Channel" -> if (ch != null) {
                        viewModel.hideChannel(ch.streamId)
                        Toast.makeText(this, "${ch.name} hidden. Unhide in Settings → Channels & Guide.", Toast.LENGTH_SHORT).show()
                    }
                    else -> {
                        if (options[i].startsWith("✓ Add")) commitBulkLiveFavorites()
                        else if (options[i].startsWith("✓ Hide")) commitBulkLiveHide()
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // Favorites-tab-only long-press menu — distinct from showChannelActionsMenu/
    // showMergedChannelActionsMenu (which are shared with the Providers/browsing tabs and
    // offer "add to favorites") since every row here is already a favorite, so the useful
    // bulk action is removing, not adding. Covers both Primary and Merged items in one place
    // since this tab mixes them.
    private fun showFavoriteActionsMenu(item: CombinedFavorite) {
        val title = when (item) {
            is CombinedFavorite.Primary -> item.channel.name
            is CombinedFavorite.Merged -> "${item.channel.name} · ${item.channel.serverNickname}"
        }
        val (serverIndex, streamId) = when (item) {
            is CombinedFavorite.Primary -> -1 to item.channel.streamId
            is CombinedFavorite.Merged -> item.channel.serverIndex to item.channel.streamId
        }
        val options = mutableListOf("📺 Play on TV", TopFavoritesMenu.label(serverIndex, streamId), "Remove from Favorites", "Add to Chip", "Pin to Genre", "Select (bulk remove from favorites)")
        if (canReorderFavorites()) options.add("Reorder Favorites")
        if (item is CombinedFavorite.Primary) options.add(0, "Set Reminder")
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(title)
            .setItems(options.toTypedArray()) { _, i ->
                when (options[i]) {
                    "📺 Play on TV" -> flingLiveChannelToTv(item.name, serverIndex, streamId)
                    "Set Reminder" -> if (item is CombinedFavorite.Primary) showReminderDialog(item.channel)
                    TopFavoritesMenu.ADD, TopFavoritesMenu.REMOVE -> TopFavoritesMenu.toggle(this, prefs, serverIndex, streamId, item.name)
                    "Remove from Favorites" -> {
                        viewModel.toggleCombinedFavorite(item)
                        Toast.makeText(this, "Removed from favorites", Toast.LENGTH_SHORT).show()
                    }
                    "Add to Chip" -> showAddToChipDialog(item)
                    "Pin to Genre" -> showPinToGenreDialog(item)
                    "Select (bulk remove from favorites)" -> {
                        bulkSelectFavoritesMode = true
                        bulkSelectedFavoriteIds.add(item.id)
                        combinedFavoriteAdapter.submitBulkSelection(bulkSelectedFavoriteIds.toSet())
                        updateBulkSelectUi()
                        Toast.makeText(this, "${bulkSelectedFavoriteIds.size} selected — tap more channels, or wait to remove them", Toast.LENGTH_SHORT).show()
                        bulkSelectHandler.removeCallbacks(bulkSelectFavoritesIdleRunnable)
                        bulkSelectHandler.postDelayed(bulkSelectFavoritesIdleRunnable, 8000)
                    }
                    "Reorder Favorites" -> {
                        enterFavoritesReorderMode()
                        Toast.makeText(this, "Drag to reorder — check several to move them together, then tap Done", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // Assigns a favorite to a Favorite Folder (now also browsable as a chip — see
    // buildFolderChip) via the existing folder-picker, which already handles "+ New Folder"
    // inline. Dispatches to whichever underlying table the favorite actually belongs to, same
    // "primary vs. merged" split every other CombinedFavorite action here already makes.
    private fun showAddToChipDialog(item: CombinedFavorite) {
        showMoveToFolderDialog(item.name, onCancel = {}) { folderId ->
            when (item) {
                is CombinedFavorite.Primary -> viewModel.setChannelFavoriteFolder(item.channel.streamId, folderId)
                is CombinedFavorite.Merged -> viewModel.setMergedChannelFolder(item.channel, folderId)
            }
            Toast.makeText(this, "Updated", Toast.LENGTH_SHORT).show()
        }
    }

    // Manually forces a favorite into a built-in keyword genre chip (Sports/News/Movies/Kids/
    // Entertainment/Other) regardless of what its real category name would otherwise
    // auto-classify it as — see ChannelEntity.manualGenre kdoc. Separate from Add to Chip
    // (Favorite Folders) since these are two independent systems: folders are purely
    // user-created, genre chips are the provider-driven keyword set.
    private fun showPinToGenreDialog(item: CombinedFavorite) {
        val genres = GenreClassifier.GENRE_KEYWORDS.keys.filter { it != "All" }.toList()
        val labels = listOf("None (auto-classify)") + genres.map { favoriteGenreLabel(it) }
        AlertDialog.Builder(this)
            .setTitle("Pin \"${item.name}\" to Genre")
            .setItems(labels.toTypedArray()) { _, i ->
                val genre = if (i == 0) null else genres[i - 1]
                viewModel.setCombinedFavoritesManualGenre(listOf(item.id), genre)
                Toast.makeText(this, "Updated", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /**
     * [chosen] is the TV picked in the device sheet; without one, more than one paired TV asks which.
     * [serverIndex]/[streamId] name the channel on this phone's provider: sent as that provider's tag
     * (never its login), so a TV with the same provider plays this exact copy, not a namesake.
     */
    private fun flingLiveChannelToTv(channelName: String, serverIndex: Int, streamId: Int, chosen: com.iptvapp.handoff.Peer? = null) {
        val peers = com.iptvapp.handoff.Handoff.registry(this).all().filter { it.isTv }
        if (chosen == null && peers.size > 1) {
            androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle("Play on which TV?")
                .setItems(peers.map { it.label }.toTypedArray()) { _, i -> flingLiveChannelToTv(channelName, serverIndex, streamId, peers[i]) }
                .setNegativeButton("Cancel", null)
                .show()
            return
        }
        if (chosen == null && peers.isEmpty()) {
            androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle("Play on TV")
                .setMessage("No paired TV found.\n\nOpen MKTV on your TV, then open Remote on this phone to pair.")
                .setPositiveButton("Open Remote") { _, _ ->
                    startActivity(Intent(this, com.iptvapp.ui.remote.RemoteActivity::class.java))
                }
                .setNegativeButton("Cancel", null)
                .show()
            return
        }
        val picked = chosen ?: peers.first()
        lifecycleScope.launch {
            // A TV may have a new address since (router restart): look on the network first, as Send to TV does.
            kotlinx.coroutines.withTimeoutOrNull(3_500L) { com.iptvapp.handoff.HandoffDiscovery.refresh(this@HomeActivity, 2_500L) }
            val tv = com.iptvapp.handoff.Handoff.registry(this@HomeActivity).bySecret(picked.secret) ?: picked
            val host = tv.lastHost
            if (host.isNullOrBlank()) {
                Toast.makeText(this@HomeActivity, "TV address unknown - open Remote first to reconnect", Toast.LENGTH_SHORT).show()
                return@launch
            }
            val port = if (tv.lastPort > 0) tv.lastPort else com.iptvapp.remote.RemoteControlServer.PORT
            withContext(Dispatchers.IO) {
            try {
                val now = System.currentTimeMillis()
                val tag = if (streamId > 0) com.iptvapp.sync.LocalSyncManager.get(this@HomeActivity).providerTag(tv.secret, serverIndex) else null
                val body = org.json.JSONObject().put("cmd", "tune").put("name", channelName)
                    .apply { if (tag != null) put("p", tag).put("sid", streamId) }.toString()
                val sig = com.iptvapp.remote.RemoteControlServer.sign(tv.secret, "POST", "/command", now, body)
                val url = java.net.URL("http://${com.iptvapp.remote.RemoteControlServer.hostForUrl(host)}:$port/command")
                val conn = (url.openConnection() as java.net.HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 4000
                    readTimeout = 4000
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json; charset=utf-8")
                    setRequestProperty("X-MKTV-Time", now.toString())
                    setRequestProperty("X-MKTV-Sig", sig)
                }
                conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                val code = conn.responseCode
                // The TV says why it refused (MKTV not on screen there, say).
                val err = if (code in 200..299) "" else try {
                    org.json.JSONObject(conn.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()).optString("error")
                } catch (_: Exception) { "" }
                withContext(Dispatchers.Main) {
                    if (code in 200..299) {
                        Toast.makeText(this@HomeActivity, "Playing $channelName on ${tv.label}", Toast.LENGTH_SHORT).show()
                    } else {
                        val message = when {
                            code == 401 && err == "clock" -> "This phone's clock and ${tv.label}'s differ - set both to automatic time"
                            code == 401 -> "${tv.label} doesn't know this phone any more - pair again in Remote"
                            err.isNotBlank() -> err
                            else -> "Could not tune on ${tv.label} (HTTP $code)"
                        }
                        Toast.makeText(this@HomeActivity, message, Toast.LENGTH_LONG).show()
                    }
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(this@HomeActivity, "Can't reach ${tv.label} - is MKTV open on it?", Toast.LENGTH_SHORT).show()
                }
            }
            }
        }
    }

    private fun showChannelActionsMenu(channel: ChannelEntity) {
        lifecycleScope.launch {
            val label = viewModel.getReliabilityLabel(channel.streamId)
            showChannelActionsMenuDialog(channel, label)
        }
    }

    private fun showChannelActionsMenuDialog(channel: ChannelEntity, reliabilityLabel: String?) {
        val title = if (reliabilityLabel != null) "${channel.name}\n$reliabilityLabel" else channel.name
        val options = mutableListOf(
            "📺 Play on TV",
            "Set Reminder",
            TopFavoritesMenu.label(-1, channel.streamId),
            if (bulkSelectedIds.contains(channel.streamId)) "Deselect (bulk)" else "Select (bulk add to favorites)",
            "Hide Channel",
            "Channels Like This",
            ALL_SOURCES
        )
        // Settings → Channel Numbers: give this channel its own number.
        val editNumber = channel.customNum?.let { getString(R.string.lcn_edit_action_with, it) }
            ?: getString(R.string.lcn_edit_action)
        options.add(editNumber)
        if (bulkSelectMode && bulkSelectedIds.isNotEmpty()) {
            options.add(0, "✓ Hide ${bulkSelectedIds.size} selected")
            options.add(0, "✓ Add ${bulkSelectedIds.size} selected to favorites")
        }
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(title)
            .setItems(options.toTypedArray()) { _, i ->
                if (options[i] == editNumber) {
                    com.iptvapp.ui.channel.ChannelNumberDialog.show(this, channel, repository)
                    return@setItems
                }
                when (options[i]) {
                    ALL_SOURCES -> com.iptvapp.ui.player.ChannelSourcesDialog.show(this, repository, channel.name, smartChannels, currentFocus, -1, channel.streamId) { u, t, s, si, m -> openPlayer(u, t, s, serverIndex = si, mergedStreamId = m) }
                    "📺 Play on TV" -> flingLiveChannelToTv(channel.name, -1, channel.streamId)
                    "Set Reminder" -> showReminderDialog(channel)
                    TopFavoritesMenu.ADD, TopFavoritesMenu.REMOVE -> TopFavoritesMenu.toggle(this, prefs, -1, channel.streamId, channel.name)
                    "Select (bulk add to favorites)" -> {
                        bulkSelectMode = true
                        bulkSelectedIds.add(channel.streamId)
                        channelAdapter.submitBulkSelection(bulkSelectedIds.toSet())
                        updateBulkSelectUi()
                        Toast.makeText(this, "${bulkSelectedIds.size} selected — tap more channels, or wait to move/add them", Toast.LENGTH_SHORT).show()
                        bulkSelectHandler.removeCallbacks(bulkSelectIdleRunnable)
                        bulkSelectHandler.postDelayed(bulkSelectIdleRunnable, 8000)
                    }
                    "Deselect (bulk)" -> {
                        bulkSelectedIds.remove(channel.streamId)
                        channelAdapter.submitBulkSelection(bulkSelectedIds.toSet())
                        updateBulkSelectUi()
                        if (bulkSelectedIds.isEmpty()) {
                            bulkSelectMode = false
                            bulkSelectHandler.removeCallbacks(bulkSelectIdleRunnable)
                        }
                    }
                    "Hide Channel" -> {
                        viewModel.hideChannel(channel.streamId)
                        Toast.makeText(this, "${channel.name} hidden. Unhide in Settings → Channels & Guide.", Toast.LENGTH_SHORT).show()
                    }
                    "Channels Like This" -> showSimilarChannelsSheet(channel)
                    else -> if (options[i].startsWith("✓ Add")) {
                        viewModel.bulkAddFavorites(bulkSelectedIds.toList())
                        Toast.makeText(this, "Added ${bulkSelectedIds.size} channels to favorites", Toast.LENGTH_SHORT).show()
                        clearBulkSelection()
                    } else if (options[i].startsWith("✓ Hide")) {
                        val count = bulkSelectedIds.size
                        viewModel.bulkHideChannels(bulkSelectedIds.toList())
                        Toast.makeText(this, "$count channels hidden", Toast.LENGTH_SHORT).show()
                        clearBulkSelection()
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun clearBulkSelection() {
        bulkSelectedIds.clear()
        bulkSelectMode = false
        bulkSelectHandler.removeCallbacks(bulkSelectIdleRunnable)
        channelAdapter.submitBulkSelection(emptySet())
        updateBulkSelectUi()
    }

    // Long-press entry point for a merged-series category — offers the existing bulk-hide flow
    // plus a new "Favorite All Shows" shortcut (favorites every series in the category at once,
    // into an optional folder, instead of tapping each show individually).
    private fun showSeriesCategoryLongPressMenu(category: CategoryEntity) {
        val serverIndex = category.categoryId.substringBefore(':', "").toIntOrNull() ?: return
        val categoryId = category.categoryId.substringAfter(':', "").let { if (it == NO_CATEGORY_ID) null else it }
        val categoryName = category.categoryName.substringBeforeLast(" (")
        val options = arrayOf("★ Favorite All Shows", "👁 Hide Category")
        AlertDialog.Builder(this)
            .setTitle(categoryName)
            .setItems(options) { _, which ->
                when (which) {
                    0 -> showMoveToFolderDialog("Favorite all of \"$categoryName\" to", onCancel = {}) { folderId ->
                        viewModel.favoriteMergedSeriesCategory(serverIndex, categoryId, folderId)
                        Toast.makeText(this, "Added to Favorites", Toast.LENGTH_SHORT).show()
                    }
                    1 -> showCategoryBulkHideDialog(category, isSeries = true)
                }
            }
            .show()
    }

    // Long-press entry point for Movies/Series category bulk-hide — turns on checkbox mode
    // immediately (same as channel bulk-select's long-press), rather than opening a dialog per
    // tap. Plain taps on other categories toggle their checkbox (see onCategoryClick's bulk
    // branch); an 8s idle timer then prompts Hide Selected / Unselect All.
    private fun showCategoryBulkHideDialog(category: CategoryEntity, isSeries: Boolean) {
        categoryBulkSelectMode = true
        categoryBulkSelectIsSeries = isSeries
        bulkSelectedCategoryIds.add(category.categoryId)
        categoryAdapter.submitBulkSelection(bulkSelectedCategoryIds.toSet())
        Toast.makeText(this, "${bulkSelectedCategoryIds.size} selected — tap more categories to hide", Toast.LENGTH_SHORT).show()
        bulkSelectHandler.removeCallbacks(bulkSelectCategoryIdleRunnable)
        bulkSelectHandler.postDelayed(bulkSelectCategoryIdleRunnable, 8000)
    }

    private fun showMoveToFolderDialog(channel: com.iptvapp.data.local.entities.MergedChannelEntity) {
        showMoveToFolderDialog("Move \"${channel.name}\" to", onCancel = {}) { folderId ->
            viewModel.setMergedChannelFolder(channel, folderId)
            Toast.makeText(this, "Moved", Toast.LENGTH_SHORT).show()
        }
    }

    // Long-press menu for merged/Providers channels — the applicable subset of the primary
    // list's channel actions (no Record/Hide: those are wired to the primary channels table).
    private fun showMergedChannelActionsMenu(channel: com.iptvapp.data.local.entities.MergedChannelEntity) {
        val key = "${channel.serverIndex}:${channel.streamId}"
        val options = mutableListOf(
            "Play Fullscreen",
            if (channel.isFavorite) "Remove from Favorites" else "Add to Favorites",
            TopFavoritesMenu.label(channel.serverIndex, channel.streamId),
            if (bulkSelectedMergedKeys.contains(key)) "Deselect (bulk)" else "Select (bulk add to favorites)"
        )
        if (channel.isFavorite) options.add("Move to Folder")
        options.add(ALL_SOURCES)
        if (bulkSelectMergedMode && bulkSelectedMergedKeys.isNotEmpty()) {
            options.add(0, "✓ Hide ${bulkSelectedMergedKeys.size} selected")
            options.add(0, "✓ Add ${bulkSelectedMergedKeys.size} selected to favorites")
        }
        AlertDialog.Builder(this)
            .setTitle("${channel.name} · ${channel.serverNickname}")
            .setItems(options.toTypedArray()) { _, which ->
                when (options[which]) {
                    ALL_SOURCES -> com.iptvapp.ui.player.ChannelSourcesDialog.show(this, repository, channel.name, smartChannels, currentFocus, channel.serverIndex, channel.streamId) { u, t, s, si, m -> openPlayer(u, t, s, serverIndex = si, mergedStreamId = m) }
                    "Play Fullscreen" -> lifecycleScope.launch {
                        try {
                            val url = viewModel.getMergedLiveStreamUrl(channel.serverIndex, channel.streamId)
                            openPlayer(url, "${channel.name} · ${channel.serverNickname}", -1, serverIndex = channel.serverIndex, mergedStreamId = channel.streamId)
                        } catch (_: Exception) {
                            Toast.makeText(this@HomeActivity, "Couldn't load this channel", Toast.LENGTH_SHORT).show()
                        }
                    }
                    TopFavoritesMenu.ADD, TopFavoritesMenu.REMOVE -> TopFavoritesMenu.toggle(this, prefs, channel.serverIndex, channel.streamId, channel.name)
                    "Add to Favorites", "Remove from Favorites" -> {
                        viewModel.setMergedChannelFavorite(channel, !channel.isFavorite)
                        Toast.makeText(this, if (channel.isFavorite) "Removed from favorites" else "Added to favorites", Toast.LENGTH_SHORT).show()
                    }
                    "Select (bulk add to favorites)" -> {
                        bulkSelectMergedMode = true
                        bulkSelectedMergedKeys.add(key)
                        mergedChannelAdapter.submitBulkSelection(bulkSelectedMergedKeys.toSet())
                        updateBulkSelectUi()
                        Toast.makeText(this, "${bulkSelectedMergedKeys.size} selected — tap more channels, or wait to add them", Toast.LENGTH_SHORT).show()
                        bulkSelectHandler.removeCallbacks(bulkSelectMergedIdleRunnable)
                        bulkSelectHandler.postDelayed(bulkSelectMergedIdleRunnable, 8000)
                    }
                    "Deselect (bulk)" -> {
                        bulkSelectedMergedKeys.remove(key)
                        mergedChannelAdapter.submitBulkSelection(bulkSelectedMergedKeys.toSet())
                        updateBulkSelectUi()
                        if (bulkSelectedMergedKeys.isEmpty()) {
                            bulkSelectMergedMode = false
                            bulkSelectHandler.removeCallbacks(bulkSelectMergedIdleRunnable)
                        }
                    }
                    "Move to Folder" -> showMoveToFolderDialog(channel)
                    else -> if (options[which].startsWith("✓ Add")) {
                        bulkSelectHandler.removeCallbacks(bulkSelectMergedIdleRunnable)
                        viewModel.bulkAddMergedFavorites(bulkSelectedMergedKeys.toSet())
                        Toast.makeText(this, "Added ${bulkSelectedMergedKeys.size} channels to favorites", Toast.LENGTH_SHORT).show()
                        clearBulkSelectionMerged()
                    } else if (options[which].startsWith("✓ Hide")) {
                        bulkSelectHandler.removeCallbacks(bulkSelectMergedIdleRunnable)
                        commitBulkHideMerged()
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showMoveToFolderDialog(title: String, onCancel: () -> Unit, onPicked: (Int?) -> Unit) {
        val folders = viewModel.favoriteFolders.value
        val labels = mutableListOf("Unsorted") + folders.map { it.name } + "+ New Folder"
        AlertDialog.Builder(this)
            .setTitle(title)
            .setItems(labels.toTypedArray()) { _, i ->
                when (i) {
                    0 -> onPicked(null)
                    labels.size - 1 -> {
                        val et = android.widget.EditText(this).apply { hint = "Folder name" }
                        AlertDialog.Builder(this)
                            .setTitle("New Folder")
                            .setView(et)
                            .setPositiveButton("Create") { _, _ ->
                                val name = et.text.toString().trim()
                                if (name.isNotEmpty()) {
                                    lifecycleScope.launch {
                                        val newId = viewModel.createFavoriteFolderAndGetId(name)
                                        onPicked(newId)
                                    }
                                }
                            }
                            .setNegativeButton("Cancel", null)
                            .show()
                    }
                    else -> onPicked(folders[i - 1].id)
                }
            }
            // Only the explicit Cancel button clears the selection — tapping outside just
            // dismisses this dialog so you can keep tapping more channels to add to it (the
            // AlertDialog default of cancelable-by-tap-outside is left alone; onCancel is
            // deliberately NOT wired to setOnCancelListener, which fires for that case too).
            .setNegativeButton("Cancel") { _, _ -> onCancel() }
            .show()
    }

    private fun showSimilarChannelsSheet(channel: ChannelEntity) {
        viewModel.loadSimilarChannels(channel)
        val rv = androidx.recyclerview.widget.RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(this@HomeActivity)
        }
        val dialog = androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("Channels like ${channel.name}")
            .setView(rv)
            .setNegativeButton("Close") { _, _ -> viewModel.clearSimilarChannels() }
            .create()
        val similarAdapter = ChannelAdapter(
            onChannelClick = { similar ->
                dialog.dismiss()
                viewModel.clearSimilarChannels()
                lifecycleScope.launch { playInMiniPlayer(similar) }
            },
            onFavoriteClick = { similar -> viewModel.toggleChannelFavorite(similar.streamId) }
        )
        rv.adapter = similarAdapter
        val list = lifecycleScope.launch { viewModel.similarChannels.collect { similarAdapter.submitList(it) } }
        dialog.setOnDismissListener { list.cancel() }
        dialog.show()
    }

    private fun showReminderDialog(channel: ChannelEntity) {
        lifecycleScope.launch {
            val nowSec = System.currentTimeMillis() / 1000
            val epgList = try {
                viewModel.getUpcomingEpg(channel.streamId)
            } catch (e: Exception) { com.iptvapp.util.rethrowIfCancelled(e); emptyList() }

            if (epgList.isEmpty()) {
                val options = arrayOf("In 15 minutes", "In 30 minutes", "In 1 hour", "In 2 hours")
                val deltas = longArrayOf(15 * 60 * 1000L, 30 * 60 * 1000L, 60 * 60 * 1000L, 120 * 60 * 1000L)
                androidx.appcompat.app.AlertDialog.Builder(this@HomeActivity)
                    .setTitle("Remind me about ${channel.name}")
                    .setItems(options) { _, i ->
                        val startMs = System.currentTimeMillis() + deltas[i]
                        showReminderOrRecordChoice(channel, channel.name, startMs, 60 * 60_000L, options[i])
                    }
                    .setNegativeButton("Cancel", null).show()
                return@launch
            }

            val fmt = SimpleDateFormat("h:mm a", Locale.getDefault())
            val labels = epgList.map { epg ->
                val startMs = if (epg.startTimestamp > 1_000_000_000_000L) epg.startTimestamp else epg.startTimestamp * 1000L
                val minUntil = ((startMs - System.currentTimeMillis()) / 60000).coerceAtLeast(0)
                val timeStr = if (minUntil == 0L) "Now" else "in ${minUntil}min"
                "${epg.title} (${fmt.format(Date(startMs))} — $timeStr)"
            }.toTypedArray()

            androidx.appcompat.app.AlertDialog.Builder(this@HomeActivity)
                .setTitle("Remind me — ${channel.name}")
                .setItems(labels) { _, i ->
                    val epg = epgList[i]
                    val startMs = if (epg.startTimestamp > 1_000_000_000_000L) epg.startTimestamp else epg.startTimestamp * 1000L
                    val stopMs = if (epg.stopTimestamp > 1_000_000_000_000L) epg.stopTimestamp else epg.stopTimestamp * 1000L
                    val durationMs = (stopMs - startMs).takeIf { it > 0 } ?: 60 * 60_000L
                    showReminderOrRecordChoice(channel, epg.title, startMs, durationMs, epg.title)
                }
                .setNegativeButton("Cancel", null).show()
        }
    }

    /** "Remind me" already existed; recording a program used to require separately opening
     * Recordings and re-entering the channel/time/duration by hand even though this dialog
     * already knows all three — this lets either action reuse the same picked program/time. */
    private fun showReminderOrRecordChoice(
        channel: ChannelEntity, programTitle: String, startMs: Long, durationMs: Long, label: String,
        onReminderSet: () -> Unit = {}
    ) {
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(programTitle)
            .setItems(arrayOf("Remind Me", "Record This")) { _, which ->
                when (which) {
                    0 -> {
                        ChannelTimerScheduler.schedule(this, channel.streamId, channel.name, programTitle, startMs)
                        Toast.makeText(this, "Reminder set for $label", Toast.LENGTH_SHORT).show()
                        onReminderSet()
                    }
                    1 -> startActivity(Intent(this, com.iptvapp.ui.recordings.RecordingSchedulerActivity::class.java).apply {
                        putExtra(com.iptvapp.ui.recordings.RecordingSchedulerActivity.EXTRA_PREFILL_STREAM_ID, channel.streamId)
                        putExtra(com.iptvapp.ui.recordings.RecordingSchedulerActivity.EXTRA_PREFILL_START_MS, startMs)
                        putExtra(com.iptvapp.ui.recordings.RecordingSchedulerActivity.EXTRA_PREFILL_DURATION_MS, durationMs)
                    })
                }
            }
            .show()
    }

    private fun showWhatsOnNow() {
        val channels = viewModel.channels.value.ifEmpty { return }
        val epgTextMap = viewModel.channelEpgText.value
        val epgProgressMap = viewModel.channelEpgProgress.value

        val withProgram = channels.filter { epgTextMap[it.streamId]?.isNotBlank() == true }
            .ifEmpty { channels }

        val inflater = layoutInflater
        val rv = androidx.recyclerview.widget.RecyclerView(this).apply {
            layoutManager = androidx.recyclerview.widget.LinearLayoutManager(this@HomeActivity)
            setPadding(0, 8, 0, 8)
        }

        val dialog = androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("What's On Now")
            .setView(rv)
            .setNegativeButton("Close", null)
            .create()

        val adapter = object : androidx.recyclerview.widget.RecyclerView.Adapter<androidx.recyclerview.widget.RecyclerView.ViewHolder>() {
            inner class VH(val v: android.view.View) : androidx.recyclerview.widget.RecyclerView.ViewHolder(v)
            override fun getItemCount() = withProgram.size
            override fun onCreateViewHolder(parent: android.view.ViewGroup, viewType: Int): VH {
                val view = inflater.inflate(com.iptvapp.R.layout.item_whats_on, parent, false)
                return VH(view)
            }
            override fun onBindViewHolder(holder: androidx.recyclerview.widget.RecyclerView.ViewHolder, position: Int) {
                val ch = withProgram[position]
                val v = holder.itemView
                v.findViewById<android.widget.TextView>(com.iptvapp.R.id.tvWonChannel).text = ch.name
                v.findViewById<android.widget.TextView>(com.iptvapp.R.id.tvWonProgram).text = epgTextMap[ch.streamId] ?: ""
                val progress = epgProgressMap[ch.streamId] ?: 0
                val pb = v.findViewById<android.widget.ProgressBar>(com.iptvapp.R.id.pbWonProgress)
                pb.progress = progress
                pb.visibility = if (progress > 0) android.view.View.VISIBLE else android.view.View.INVISIBLE
                com.bumptech.glide.Glide.with(v)
                    .load(ch.streamIcon)
                    .placeholder(com.iptvapp.R.drawable.ph_channel)
                    .into(v.findViewById(com.iptvapp.R.id.ivWonLogo))
                v.setOnClickListener {
                    dialog.dismiss()
                    lifecycleScope.launch {
                        playInMiniPlayer(ch)
                        viewModel.markChannelWatched(ch.streamId)
                        viewModel.setCurrentlyPlaying(ch.streamId)
                    }
                }
            }
        }
        rv.adapter = adapter
        dialog.show()
        dialog.window?.setLayout(
            (resources.displayMetrics.widthPixels * 0.92).toInt(),
            (resources.displayMetrics.heightPixels * 0.75).toInt()
        )
    }

    // Long-press Refresh (Favorites) — quick primary-provider connection check, without opening
    // Settings > Provider Speed Test. Reuses that same multi-provider test and just filters the
    // result down to serverIndex -1 (primary), since Providers tab structurally can't show a
    // primary row (its server list is sourced from merged_channels, extra providers only).
    private suspend fun showPrimaryProviderSpeedTest() {
        val dialog = androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("Primary Provider")
            .setMessage("Testing connection…")
            .setPositiveButton("OK", null)
            .show()
        val result = viewModel.testPrimaryProviderSpeed()
        val tcpStr = if (result.tcpAvgMs != null) "TCP Ping: ${result.tcpAvgMs}ms avg (${result.tcpSuccessCount}/3)" else "TCP Ping: failed"
        val httpStr = if (result.httpMs != null) "HTTP Response: ${result.httpMs}ms" else "HTTP Response: failed"
        val errorLine = result.error?.let { "\n$it" } ?: ""
        dialog.setMessage("${result.nickname}\n$tcpStr\n$httpStr\nServer: ${result.host}$errorLine")
    }

    // Long-press "What's On" — a single chronological feed of what's airing next across every
    // favorite channel, instead of checking channel-by-channel. Reuses the same row layout as
    // showWhatsOnNow() but shows a start-time instead of a live progress bar (nothing has
    // started yet for these entries by definition).
    private fun showUpNextTicker() {
        lifecycleScope.launch {
            val entries = viewModel.getUpNextTicker()
            if (entries.isEmpty()) {
                Toast.makeText(this@HomeActivity, "No upcoming EPG data for your favorites", Toast.LENGTH_SHORT).show()
                return@launch
            }
            val timeFmt = java.text.SimpleDateFormat("h:mm a", java.util.Locale.getDefault())
            val inflater = layoutInflater
            val rv = androidx.recyclerview.widget.RecyclerView(this@HomeActivity).apply {
                layoutManager = androidx.recyclerview.widget.LinearLayoutManager(this@HomeActivity)
                setPadding(0, 8, 0, 8)
            }
            val dialog = androidx.appcompat.app.AlertDialog.Builder(this@HomeActivity)
                .setTitle("Up Next — Favorites")
                .setView(rv)
                .setNegativeButton("Close", null)
                .create()
            val adapter = object : androidx.recyclerview.widget.RecyclerView.Adapter<androidx.recyclerview.widget.RecyclerView.ViewHolder>() {
                inner class VH(val v: android.view.View) : androidx.recyclerview.widget.RecyclerView.ViewHolder(v)
                override fun getItemCount() = entries.size
                override fun onCreateViewHolder(parent: android.view.ViewGroup, viewType: Int): VH {
                    val view = inflater.inflate(com.iptvapp.R.layout.item_whats_on, parent, false)
                    return VH(view)
                }
                override fun onBindViewHolder(holder: androidx.recyclerview.widget.RecyclerView.ViewHolder, position: Int) {
                    val entry = entries[position]
                    val v = holder.itemView
                    v.findViewById<android.widget.TextView>(com.iptvapp.R.id.tvWonChannel).text = entry.channel.name
                    v.findViewById<android.widget.TextView>(com.iptvapp.R.id.tvWonProgram).text =
                        "${timeFmt.format(java.util.Date(entry.startTimestamp))} · ${entry.title}"
                    v.findViewById<android.widget.ProgressBar>(com.iptvapp.R.id.pbWonProgress).visibility = View.INVISIBLE
                    com.bumptech.glide.Glide.with(v)
                        .load(entry.channel.streamIcon)
                        .placeholder(com.iptvapp.R.drawable.ph_channel)
                        .into(v.findViewById(com.iptvapp.R.id.ivWonLogo))
                    v.setOnClickListener {
                        dialog.dismiss()
                        lifecycleScope.launch {
                            playInMiniPlayer(entry.channel)
                            viewModel.markChannelWatched(entry.channel.streamId)
                            viewModel.setCurrentlyPlaying(entry.channel.streamId)
                        }
                    }
                }
            }
            rv.adapter = adapter
            dialog.show()
            dialog.window?.setLayout(
                (resources.displayMetrics.widthPixels * 0.92).toInt(),
                (resources.displayMetrics.heightPixels * 0.75).toInt()
            )
        }
    }

    // Long-press "Series" tab — the series equivalent of showUpNextTicker(): a single feed of
    // the next unwatched/in-progress episode across every series with any watch history,
    // instead of opening each show individually to check where you left off.
    private fun showContinueSeriesTicker() {
        lifecycleScope.launch {
            val entries = viewModel.getContinueSeriesTicker()
            if (entries.isEmpty()) {
                Toast.makeText(this@HomeActivity, "No in-progress series yet", Toast.LENGTH_SHORT).show()
                return@launch
            }
            val inflater = layoutInflater
            val rv = androidx.recyclerview.widget.RecyclerView(this@HomeActivity).apply {
                layoutManager = androidx.recyclerview.widget.LinearLayoutManager(this@HomeActivity)
                setPadding(0, 8, 0, 8)
            }
            val dialog = androidx.appcompat.app.AlertDialog.Builder(this@HomeActivity)
                .setTitle("Continue Watching")
                .setView(rv)
                .setNegativeButton("Close", null)
                .create()
            val adapter = object : androidx.recyclerview.widget.RecyclerView.Adapter<androidx.recyclerview.widget.RecyclerView.ViewHolder>() {
                inner class VH(val v: android.view.View) : androidx.recyclerview.widget.RecyclerView.ViewHolder(v)
                override fun getItemCount() = entries.size
                override fun onCreateViewHolder(parent: android.view.ViewGroup, viewType: Int): VH {
                    val view = inflater.inflate(com.iptvapp.R.layout.item_whats_on, parent, false)
                    return VH(view)
                }
                override fun onBindViewHolder(holder: androidx.recyclerview.widget.RecyclerView.ViewHolder, position: Int) {
                    val entry = entries[position]
                    val v = holder.itemView
                    v.findViewById<android.widget.TextView>(com.iptvapp.R.id.tvWonChannel).text = entry.series.name
                    v.findViewById<android.widget.TextView>(com.iptvapp.R.id.tvWonProgram).text =
                        "S${entry.nextSeason}E${entry.nextEpisode} — ${entry.nextEpisodeTitle}"
                    v.findViewById<android.widget.ProgressBar>(com.iptvapp.R.id.pbWonProgress).visibility = View.INVISIBLE
                    com.bumptech.glide.Glide.with(v)
                        .load(entry.series.cover)
                        .placeholder(com.iptvapp.R.drawable.ph_channel)
                        .into(v.findViewById(com.iptvapp.R.id.ivWonLogo))
                    v.setOnClickListener {
                        dialog.dismiss()
                        lifecycleScope.launch {
                            val url = viewModel.getSeriesEpisodeUrl(entry.episodeId, entry.containerExtension)
                            startActivity(Intent(this@HomeActivity, PlayerActivity::class.java).apply {
                                putExtra("stream_url", url)
                                putExtra("stream_title", "S${entry.nextSeason}E${entry.nextEpisode} ${entry.nextEpisodeTitle}")
                                putExtra("stream_id", entry.episodeId.hashCode())
                                putExtra("is_vod", true)
                                putExtra("series_id", entry.series.seriesId)
                                putExtra("series_name", entry.series.name)
                                putExtra("season_num", entry.nextSeason)
                                putExtra("episode_num", entry.nextEpisode)
                                putExtra("sync_episode_id", entry.episodeId)
                                putExtra("resume_ms", entry.resumeMs)
                            })
                        }
                    }
                }
            }
            rv.adapter = adapter
            dialog.show()
            dialog.window?.setLayout(
                (resources.displayMetrics.widthPixels * 0.92).toInt(),
                (resources.displayMetrics.heightPixels * 0.75).toInt()
            )
        }
    }
}
