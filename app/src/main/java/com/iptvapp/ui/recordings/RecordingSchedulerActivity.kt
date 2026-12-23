package com.iptvapp.ui.recordings

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.iptvapp.data.local.IptvDatabase
import com.iptvapp.data.local.entities.CategoryEntity
import com.iptvapp.data.local.entities.ChannelEntity
import com.iptvapp.data.local.entities.RecordingEntity
import com.iptvapp.data.repository.XtreamRepository
import com.iptvapp.databinding.ActivityRecordingSchedulerBinding
import com.iptvapp.databinding.ItemRecordingBinding
import com.iptvapp.service.RecordingAlarms
import com.iptvapp.service.RecordingNotifications
import com.iptvapp.service.RecordingStarter
import com.iptvapp.util.RecordingFileUtils
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import javax.inject.Inject

@AndroidEntryPoint
class RecordingSchedulerActivity : com.iptvapp.ui.MktvActivity() {

    companion object {
        const val EXTRA_PREFILL_STREAM_ID = "prefill_stream_id"
        const val EXTRA_PREFILL_START_MS = "prefill_start_ms"
        const val EXTRA_PREFILL_DURATION_MS = "prefill_duration_ms"
        // -1/unset when prefilling a primary channel (EXTRA_PREFILL_STREAM_ID is used instead).
        const val EXTRA_PREFILL_SERVER_INDEX = "prefill_server_index"
        const val EXTRA_PREFILL_MERGED_STREAM_ID = "prefill_merged_stream_id"
        // Every scheduled recording starts a bit early and runs a bit late — the requested
        // start time isn't always exactly when a show actually begins/ends on the provider's
        // end, so this padding catches a slightly-early or slightly-late program boundary.
        private const val PRE_ROLL_MS = 20_000L
        private const val POST_ROLL_MS = 20_000L
    }

    @Inject lateinit var database: IptvDatabase
    @Inject lateinit var repository: XtreamRepository
    @Inject lateinit var prefs: com.iptvapp.data.local.PreferencesManager
    @Inject lateinit var traktManager: com.iptvapp.trakt.TraktManager

    private lateinit var binding: ActivityRecordingSchedulerBinding
    private var allChannels: List<ChannelEntity> = emptyList()
    private var allCategories: List<CategoryEntity> = emptyList()
    private var allRecordings: List<RecordingEntity> = emptyList()
    private var showingScheduleView = false
    private var dayOffset = 0
    private val dayLabelFmt = SimpleDateFormat("EEEE, MMM d", Locale.getDefault())
    private var epgNowMap: Map<Int, String> = emptyMap()
    private val dateFmt = SimpleDateFormat("MMM d, HH:mm", Locale.getDefault())

    private val recordingAdapter = RecordingAdapter(
        onDelete = { rec -> showDeleteRecordingDialog(rec) },
        onRename = { rec -> showRenameDialog(rec) },
        onRetry = { rec -> retryRecording(rec) },
        onTrimPadding = { rec -> showTrimPaddingDialog(rec) },
        onTraktCollect = { rec -> addRecordingToTraktCollection(rec) },
        onCommercials = { rec -> showCommercials(rec) }
    )

    private fun showCommercials(rec: RecordingEntity) {
        CommercialUi.showRecording(this, rec) { recordingAdapter.notifyDataSetChanged() }
    }

    override fun onResume() {
        super.onResume()
        if (::binding.isInitialized) recordingAdapter.notifyDataSetChanged()
    }

    private suspend fun deleteRecordingRow(rec: RecordingEntity) {
        database.recordingDao().delete(rec)
        com.iptvapp.util.CommercialStore.onRecordingDeleted(this, rec.id)
    }

    // Manual, one-off action (unlike scrobbling, which fires constantly during playback) — a
    // toast on failure is appropriate here, unlike scrobble errors which are tracked in a
    // StateFlow instead to avoid noisy per-scrobble toasts.
    private fun addRecordingToTraktCollection(rec: RecordingEntity) {
        lifecycleScope.launch {
            val ok = traktManager.addRecordingToCollection(rec.programTitle ?: rec.channelName)
            Toast.makeText(
                this@RecordingSchedulerActivity,
                if (ok) "Added to Trakt collection" else "Couldn't add to Trakt collection",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    // Every recording captures ~20s of pre-roll and ~20s of post-roll padding (PRE_ROLL_MS/
    // POST_ROLL_MS below) so a program that starts/ends slightly off the provider's advertised
    // schedule doesn't get clipped — this cuts exactly that padding back out, on demand, via a
    // full re-encode (same Transformer pipeline that already runs after every recording to
    // compress it) rather than a fast stream-copy. See RecordingTrimmer kdoc for why: clip-point
    // precision against raw MPEG-TS captures isn't frame-exact, which is fine for a ~20s window
    // but means this isn't instant — expect it to take roughly as long as compressing normally.
    private fun showTrimPaddingDialog(rec: RecordingEntity) {
        AlertDialog.Builder(this)
            .setTitle("Remove Padding?")
            .setMessage("Cuts the ~20 seconds of extra buffer from the start and end of \"${rec.channelName}\". This re-encodes the file and replaces it — it can't be undone.")
            .setPositiveButton("Remove Padding") { _, _ ->
                lifecycleScope.launch {
                    Toast.makeText(this@RecordingSchedulerActivity, "Removing padding…", Toast.LENGTH_SHORT).show()
                    val ok = com.iptvapp.util.RecordingTrimmer.removePadding(this@RecordingSchedulerActivity, database, rec)
                    Toast.makeText(
                        this@RecordingSchedulerActivity,
                        if (ok) "Padding removed" else "Couldn't trim this recording",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // The failed attempt's own scheduled time has already passed by the time anyone notices
    // it failed — re-recording that exact original window would be pointless. Retry instead
    // starts a fresh recording right now, for the same duration, on the same channel.
    private fun retryRecording(rec: RecordingEntity) {
        lifecycleScope.launch {
            if (rec.serverIndex == -1) {
                val channel = database.channelDao().getAllChannels().first()
                    .firstOrNull { it.streamId == rec.streamId }
                if (channel == null) {
                    Toast.makeText(this@RecordingSchedulerActivity, "Channel no longer available", Toast.LENGTH_SHORT).show()
                    return@launch
                }
                deleteRecordingRow(rec)
                scheduleRecording(channel, System.currentTimeMillis(), rec.durationMs)
            } else {
                val channel = repository.getMergedChannelByIndexAndId(rec.serverIndex, rec.streamId)
                if (channel == null) {
                    Toast.makeText(this@RecordingSchedulerActivity, "Channel no longer available", Toast.LENGTH_SHORT).show()
                    return@launch
                }
                deleteRecordingRow(rec)
                scheduleMergedRecording(channel, System.currentTimeMillis(), rec.durationMs)
            }
        }
    }

    // "Remove from list" and "delete the actual file from device storage" are two different
    // user intents — a completed recording's file can be large, so deleting it should be an
    // explicit choice, not an automatic side effect of removing the row from this screen.
    private fun showDeleteRecordingDialog(rec: RecordingEntity) {
        val canDeleteFile = rec.status == "DONE" || rec.status == "FAILED"
        AlertDialog.Builder(this)
            .setTitle("Delete Recording?")
            .setMessage(rec.channelName)
            .also { builder ->
                if (canDeleteFile) {
                    builder.setPositiveButton("Delete + Remove File") { _, _ ->
                        lifecycleScope.launch {
                            cancelRecordingAlarm(rec.id)
                            RecordingFileUtils.deleteFile(this@RecordingSchedulerActivity, rec.outputPath)
                            deleteRecordingRow(rec)
                        }
                    }
                    builder.setNeutralButton("Remove from List Only") { _, _ ->
                        lifecycleScope.launch {
                            cancelRecordingAlarm(rec.id)
                            deleteRecordingRow(rec)
                        }
                    }
                } else {
                    builder.setPositiveButton("Delete") { _, _ ->
                        lifecycleScope.launch {
                            cancelRecordingAlarm(rec.id)
                            deleteRecordingRow(rec)
                        }
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showRenameDialog(rec: RecordingEntity) {
        val input = EditText(this).apply {
            setText(rec.channelName)
            setSelection(text.length)
            setPadding(48, 24, 48, 24)
        }
        AlertDialog.Builder(this)
            .setTitle("Rename Recording")
            .setView(input)
            .setPositiveButton("Save") { _, _ ->
                val name = input.text.toString().trim()
                if (name.isNotEmpty()) {
                    lifecycleScope.launch { database.recordingDao().rename(rec.id, name) }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showRecordingStorageSettingsDialog() {
        val container = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(48, 24, 48, 0)
        }
        val folderLabel = android.widget.TextView(this).apply {
            text = "Folder name (under Movies/)"
            setTextColor(android.graphics.Color.WHITE)
        }
        val folderInput = EditText(this).apply {
            setPadding(0, 16, 0, 24)
        }
        val retentionLabel = android.widget.TextView(this).apply {
            text = "Auto-delete recordings after"
            setTextColor(android.graphics.Color.WHITE)
        }
        val retentionOptions = listOf("Never" to 0, "7 days" to 7, "14 days" to 14, "30 days" to 30, "60 days" to 60, "90 days" to 90)
        val retentionSpinner = android.widget.Spinner(this)
        retentionSpinner.adapter = android.widget.ArrayAdapter(
            this, android.R.layout.simple_spinner_item, retentionOptions.map { it.first }
        ).apply { setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }

        container.addView(folderLabel)
        container.addView(folderInput)
        container.addView(retentionLabel)
        container.addView(retentionSpinner)
        // Recording size (v7.01): how a finished recording is re-encoded.
        val hevc = com.iptvapp.service.RecordingCompressor.canEncodeHevc()
        val sizeOptions = listOf(
            (if (hevc) "Compact (H.265, about half the size)" else "Compact (this device: same as Standard)") to "compact",
            "Standard (H.264)" to "standard",
            "Original (not re-encoded, largest)" to "original"
        )
        val sizeLabel = android.widget.TextView(this).apply {
            text = "Recording size"
            setTextColor(retentionLabel.currentTextColor)
            setPadding(0, 24, 0, 0)
        }
        val sizeSpinner = android.widget.Spinner(this)
        sizeSpinner.adapter = android.widget.ArrayAdapter(
            this, android.R.layout.simple_spinner_item, sizeOptions.map { it.first }
        ).apply { setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
        container.addView(sizeLabel)
        container.addView(sizeSpinner)

        lifecycleScope.launch {
            folderInput.setText(prefs.recordingFolderName.first())
            val savedDays = prefs.autoDeleteRecordingsDays.first()
            retentionSpinner.setSelection(retentionOptions.indexOfFirst { it.second == savedDays }.coerceAtLeast(0))
            val savedSize = prefs.recordingSize.first()
            sizeSpinner.setSelection(sizeOptions.indexOfFirst { it.second == savedSize }.coerceAtLeast(0))
        }

        AlertDialog.Builder(this)
            .setTitle("Recording Storage")
            .setView(container)
            .setPositiveButton("Save") { _, _ ->
                val folderName = folderInput.text.toString().trim().ifEmpty { "MKTV" }
                    .replace(Regex("[^a-zA-Z0-9 _-]"), "_")
                val days = retentionOptions[retentionSpinner.selectedItemPosition].second
                val size = sizeOptions[sizeSpinner.selectedItemPosition].second
                lifecycleScope.launch {
                    prefs.setRecordingFolderName(folderName)
                    prefs.setAutoDeleteRecordingsDays(days)
                    prefs.setRecordingSize(size)
                    com.iptvapp.worker.BackgroundWork.applyRecordingCleanup(this@RecordingSchedulerActivity, days)
                    Toast.makeText(this@RecordingSchedulerActivity, "New recordings will save to Movies/$folderName", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun toggleScheduleView() {
        showingScheduleView = !showingScheduleView
        if (showingScheduleView) {
            dayOffset = 0
            binding.rvRecordings.visibility = View.GONE
            binding.dayPagingHeader.visibility = View.VISIBLE
            binding.scheduleScroll.visibility = View.VISIBLE
            binding.tvEmpty.visibility = View.GONE
            refreshScheduleView()
        } else {
            binding.rvRecordings.visibility = View.VISIBLE
            binding.dayPagingHeader.visibility = View.GONE
            binding.scheduleScroll.visibility = View.GONE
            binding.tvEmpty.visibility = if (allRecordings.isEmpty()) View.VISIBLE else View.GONE
        }
    }

    private fun refreshScheduleView() {
        val dayStartMs = DayScheduleView.dayStartMsForOffset(dayOffset)
        binding.tvDayLabel.text = dayLabelFmt.format(Date(dayStartMs))
        binding.dayScheduleView.submitDay(dayStartMs, allRecordings, isToday = dayOffset == 0)
    }

    // Same actions the flat list's row already offers, just entered from a schedule block
    // instead — no new business logic, only a new tap target for existing functionality.
    private fun onScheduleBlockClick(rec: RecordingEntity) {
        when (rec.status) {
            "DONE" -> playFile(rec)
            "FAILED" -> retryRecording(rec)
            else -> showDeleteRecordingDialog(rec)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityRecordingSchedulerBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.btnSeriesRecording.setOnClickListener { startActivity(Intent(this, SeriesRecordingActivity::class.java)) }
        if (savedInstanceState == null) startFromNotification(intent)

        binding.btnBack.setOnClickListener { finish() }
        binding.rvRecordings.layoutManager = LinearLayoutManager(this)
        binding.rvRecordings.adapter = recordingAdapter
        CommercialUi.watchLibrary(this) { recordingAdapter.notifyDataSetChanged() }
        binding.fabAdd.setOnClickListener { showAddRecordingChooser() }

        binding.dayScheduleView.onBlockClick = { rec -> onScheduleBlockClick(rec) }
        binding.dayScheduleView.onBlockLongClick = { rec -> showRenameDialog(rec) }
        binding.btnToggleScheduleView.setOnClickListener { toggleScheduleView() }
        binding.btnRecordingStorageSettings.setOnClickListener { showRecordingStorageSettingsDialog() }
        binding.btnCommercialDetection.setOnClickListener { CommercialUi.showSettings(this) }
        binding.btnDayPrev.setOnClickListener { dayOffset -= 1; refreshScheduleView() }
        binding.btnDayNext.setOnClickListener { dayOffset += 1; refreshScheduleView() }

        lifecycleScope.launch {
            traktManager.isConnected.collect { recordingAdapter.setTraktConnected(it) }
        }

        lifecycleScope.launch {
            allCategories = database.categoryDao().getCategoriesByType("live").first()
                .filter { it.categoryName.startsWith("US|", ignoreCase = true) }
            val usCategoryIds = allCategories.map { it.categoryId }.toSet()
            allChannels = database.channelDao().getAllChannels().first()
                .filter { it.categoryId in usCategoryIds }

            // Build a "currently airing" map for the channel picker
            val nowMs = System.currentTimeMillis()
            val nowSec = nowMs / 1000L
            epgNowMap = database.epgDao().getCurrentlyAiring(nowSec)
                .associate { it.streamId to it.title }
        }

        lifecycleScope.launch { cleanupStaleRecordings() }


        lifecycleScope.launch {
            database.recordingDao().getAll().collect { list ->
                allRecordings = list
                recordingAdapter.submitList(list)
                binding.tvEmpty.visibility = if (list.isEmpty() && !showingScheduleView) View.VISIBLE else View.GONE
                if (showingScheduleView) refreshScheduleView()
            }
        }

        val prefillServerIndex = intent.getIntExtra(EXTRA_PREFILL_SERVER_INDEX, -1)
        val prefillStreamId = intent.getIntExtra(EXTRA_PREFILL_STREAM_ID, -1)
        val prefillMergedStreamId = intent.getIntExtra(EXTRA_PREFILL_MERGED_STREAM_ID, -1)
        if (prefillServerIndex != -1 && prefillMergedStreamId != -1) {
            val rawPrefillStartMs = intent.getLongExtra(EXTRA_PREFILL_START_MS, 0L)
            val rawPrefillDurationMs = intent.getLongExtra(EXTRA_PREFILL_DURATION_MS, 60 * 60_000L)
            // Already under way (Record tapped mid-show from the guide or a show alert): record what
            // is left, up to the same end time, rather than the full length starting now.
            val prefillNowMs = System.currentTimeMillis()
            val prefillStartMs = if (rawPrefillStartMs in 1 until prefillNowMs) prefillNowMs else rawPrefillStartMs
            val prefillDurationMs = if (rawPrefillStartMs in 1 until prefillNowMs)
                (rawPrefillStartMs + rawPrefillDurationMs - prefillNowMs).coerceAtLeast(60_000L)
            else rawPrefillDurationMs
            if (rawPrefillStartMs > 0L && rawPrefillStartMs + rawPrefillDurationMs <= prefillNowMs) {
                // An old show alert or guide entry: the show is over, and scheduling it now would
                // record whatever is on instead.
                Toast.makeText(this@RecordingSchedulerActivity, "That show has already ended", Toast.LENGTH_LONG).show()
            } else             lifecycleScope.launch {
                val channel = repository.getMergedChannelByIndexAndId(prefillServerIndex, prefillMergedStreamId)
                if (channel == null) {
                    Toast.makeText(this@RecordingSchedulerActivity, "Channel not found", Toast.LENGTH_SHORT).show()
                    return@launch
                }
                scheduleMergedRecording(channel, prefillStartMs, prefillDurationMs)
            }
        } else if (prefillStreamId != -1) {
            val rawPrefillStartMs = intent.getLongExtra(EXTRA_PREFILL_START_MS, 0L)
            val rawPrefillDurationMs = intent.getLongExtra(EXTRA_PREFILL_DURATION_MS, 60 * 60_000L)
            // Already under way (Record tapped mid-show from the guide or a show alert): record what
            // is left, up to the same end time, rather than the full length starting now.
            val prefillNowMs = System.currentTimeMillis()
            val prefillStartMs = if (rawPrefillStartMs in 1 until prefillNowMs) prefillNowMs else rawPrefillStartMs
            val prefillDurationMs = if (rawPrefillStartMs in 1 until prefillNowMs)
                (rawPrefillStartMs + rawPrefillDurationMs - prefillNowMs).coerceAtLeast(60_000L)
            else rawPrefillDurationMs
            if (rawPrefillStartMs > 0L && rawPrefillStartMs + rawPrefillDurationMs <= prefillNowMs) {
                // An old show alert or guide entry: the show is over, and scheduling it now would
                // record whatever is on instead.
                Toast.makeText(this@RecordingSchedulerActivity, "That show has already ended", Toast.LENGTH_LONG).show()
            } else             lifecycleScope.launch {
                val channel = database.channelDao().getAllChannels().first()
                    .firstOrNull { it.streamId == prefillStreamId }
                if (channel == null) {
                    Toast.makeText(this@RecordingSchedulerActivity, "Channel not found", Toast.LENGTH_SHORT).show()
                    return@launch
                }
                scheduleRecording(channel, prefillStartMs, prefillDurationMs)
            }
        }
    }

    private suspend fun cleanupStaleRecordings() {
        val now = System.currentTimeMillis()
        database.recordingDao().getAll().first()
            .filter { rec ->
                when (rec.status) {
                    "RECORDING" -> (rec.scheduledStartMs + rec.durationMs) < now - 60_000L
                    // Compression runs after the raw file is already safely captured, so if the
                    // service died mid-compress the recording itself is still good — just give
                    // it a longer grace window since transcoding legitimately takes a while.
                    "COMPRESSING" -> (rec.scheduledStartMs + rec.durationMs) < now - 15 * 60_000L
                    else -> false
                }
            }
            .forEach { rec ->
                if (rec.status == "RECORDING") {
                    // The service died before finalizeTarget() ran, so this is an orphaned,
                    // truncated .pending file that will never show up in Gallery (IS_PENDING
                    // stays set) and will just sit there consuming storage forever otherwise.
                    runCatching {
                        if (rec.outputPath.startsWith("content://")) {
                            contentResolver.delete(Uri.parse(rec.outputPath), null, null)
                        } else {
                            File(rec.outputPath).delete()
                        }
                    }
                    database.recordingDao().updateStatus(rec.id, "FAILED")
                } else {
                    database.recordingDao().updateStatus(rec.id, "DONE")
                }
            }
    }

    // Kept as a separate first step rather than folding merged channels into
    // showScheduleDialog()'s existing category-drill state machine — that dialog already closes
    // over a lot of mutable filter/selection state built around ChannelEntity specifically, and
    // recording is scoped (by design, confirmed with the user) to already-favorited channels
    // from other providers rather than a full per-provider category browse, so a flat separate
    // picker is both simpler and matches the actual use case.
    private fun showAddRecordingChooser() {
        AlertDialog.Builder(this)
            .setTitle("Record a Channel")
            .setItems(arrayOf("Primary Channels", "Favorited (Any Provider)")) { _, which ->
                if (which == 0) showScheduleDialog() else showFavoritedRecordingPicker()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showFavoritedRecordingPicker() {
        lifecycleScope.launch {
            val favorites = repository.getFavoriteChannels().first().map {
                com.iptvapp.ui.home.CombinedFavorite.Primary(it, null)
            } + repository.getMergedAllFavorites().first().map {
                com.iptvapp.ui.home.CombinedFavorite.Merged(it)
            }
            if (favorites.isEmpty()) {
                Toast.makeText(this@RecordingSchedulerActivity, "No favorited channels yet", Toast.LENGTH_SHORT).show()
                return@launch
            }
            var selected: com.iptvapp.ui.home.CombinedFavorite? = favorites.firstOrNull()
            val labels = favorites.map { fav ->
                val tag = fav.serverNickname?.let { " · $it" } ?: ""
                "${fav.name}$tag"
            }.toTypedArray()
            AlertDialog.Builder(this@RecordingSchedulerActivity)
                .setTitle("Select Favorited Channel")
                .setSingleChoiceItems(labels, 0) { _, pos -> selected = favorites.getOrNull(pos) }
                .setPositiveButton("Next") { _, _ ->
                    val fav = selected ?: return@setPositiveButton
                    pickDateTime { startMs ->
                        pickDuration { durationMs ->
                            when (fav) {
                                is com.iptvapp.ui.home.CombinedFavorite.Primary -> scheduleRecording(fav.channel, startMs, durationMs)
                                is com.iptvapp.ui.home.CombinedFavorite.Merged -> scheduleMergedRecording(fav.channel, startMs, durationMs)
                            }
                        }
                    }
                }
                .setNegativeButton("Cancel", null)
                .show()
        }
    }

    private fun showScheduleDialog() {
        if (allChannels.isEmpty()) {
            Toast.makeText(this, "Channel list not loaded yet", Toast.LENGTH_SHORT).show()
            return
        }

        var filteredChannels = allChannels.toMutableList()
        var filteredCategories = allCategories.toMutableList()
        var selectedChannel: ChannelEntity? = null
        var currentCategoryId: String? = null  // null = category level, non-null = channel level

        val FILL = -1; val WRAP = -2
        val layout = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(16, 16, 16, 0)
        }

        val etSearch = android.widget.EditText(this).apply {
            hint = "Search all channels..."
            setSingleLine()
            layoutParams = android.widget.LinearLayout.LayoutParams(FILL, WRAP)
        }
        layout.addView(etSearch)

        // Breadcrumb shown when inside a category; tap to go back
        val tvBreadcrumb = android.widget.TextView(this).apply {
            textSize = 13f
            setTextColor(0xFF008CFF.toInt())
            setPadding(4, 8, 4, 4)
            layoutParams = android.widget.LinearLayout.LayoutParams(FILL, WRAP)
            visibility = View.GONE
        }
        layout.addView(tvBreadcrumb)

        val listHeight = (resources.displayMetrics.heightPixels * 0.45f).toInt()
        val listView = android.widget.ListView(this).apply {
            layoutParams = android.widget.LinearLayout.LayoutParams(FILL, listHeight)
            choiceMode = android.widget.AbsListView.CHOICE_MODE_SINGLE
        }
        layout.addView(listView)

        fun rebuildList() {
            val q = etSearch.text.toString().trim().lowercase()
            when {
                q.isNotEmpty() -> {
                    // Search across all channels regardless of category
                    filteredChannels = allChannels.filter { it.name.lowercase().contains(q) }.toMutableList()
                    listView.adapter = android.widget.ArrayAdapter(
                        this, android.R.layout.simple_list_item_activated_1,
                        filteredChannels.map { ch ->
                            val now = epgNowMap[ch.streamId]
                            if (now != null) "${ch.name}  —  $now" else ch.name
                        }
                    )
                    selectedChannel = filteredChannels.firstOrNull()
                    if (filteredChannels.isNotEmpty()) listView.setItemChecked(0, true)
                    tvBreadcrumb.visibility = View.GONE
                    listView.setOnItemClickListener { _, _, pos, _ ->
                        selectedChannel = filteredChannels.getOrNull(pos)
                    }
                }
                currentCategoryId == null -> {
                    // Category level
                    filteredCategories = allCategories.toMutableList()
                    listView.adapter = android.widget.ArrayAdapter(
                        this, android.R.layout.simple_list_item_1,
                        filteredCategories.map { cat ->
                            val count = allChannels.count { it.categoryId == cat.categoryId }
                            "📁 ${cat.categoryName}  ($count)"
                        }
                    )
                    selectedChannel = null
                    tvBreadcrumb.visibility = View.GONE
                    listView.setOnItemClickListener { _, _, pos, _ ->
                        val cat = filteredCategories.getOrNull(pos) ?: return@setOnItemClickListener
                        currentCategoryId = cat.categoryId
                        tvBreadcrumb.text = "◀ All Categories  /  ${cat.categoryName}"
                        tvBreadcrumb.visibility = View.VISIBLE
                        rebuildList()
                    }
                }
                else -> {
                    // Channel level (inside a category)
                    filteredChannels = allChannels.filter { it.categoryId == currentCategoryId }.toMutableList()
                    listView.adapter = android.widget.ArrayAdapter(
                        this, android.R.layout.simple_list_item_activated_1,
                        filteredChannels.map { ch ->
                            val now = epgNowMap[ch.streamId]
                            if (now != null) "${ch.name}  —  $now" else ch.name
                        }
                    )
                    selectedChannel = filteredChannels.firstOrNull()
                    if (filteredChannels.isNotEmpty()) listView.setItemChecked(0, true)
                    listView.setOnItemClickListener { _, _, pos, _ ->
                        selectedChannel = filteredChannels.getOrNull(pos)
                    }
                }
            }
        }

        // Breadcrumb tap → back to category list
        tvBreadcrumb.setOnClickListener {
            currentCategoryId = null
            selectedChannel = null
            rebuildList()
        }

        etSearch.addTextChangedListener(object : android.text.TextWatcher {
            override fun afterTextChanged(s: android.text.Editable) = rebuildList()
            override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) {}
        })

        rebuildList()

        AlertDialog.Builder(this)
            .setTitle("Select Channel")
            .setView(layout)
            .setPositiveButton("Next") { _, _ ->
                val ch = selectedChannel ?: run {
                    Toast.makeText(this, "No channel selected", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                pickDateTime { startMs ->
                    pickDuration { durationMs ->
                        scheduleRecording(ch, startMs, durationMs)
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun pickDateTime(onDone: (Long) -> Unit) {
        val now = Calendar.getInstance()

        DatePickerDialog(this, { _, year, month, day ->
            TimePickerDialog(this, { _, hour, minute ->
                val cal = Calendar.getInstance()
                cal.set(year, month, day, hour, minute, 0)
                cal.set(Calendar.MILLISECOND, 0)
                onDone(cal.timeInMillis)
            }, now.get(Calendar.HOUR_OF_DAY), now.get(Calendar.MINUTE), true).show()
        }, now.get(Calendar.YEAR), now.get(Calendar.MONTH), now.get(Calendar.DAY_OF_MONTH)).show()
    }

    private fun pickDuration(onDone: (Long) -> Unit) {
        val input = EditText(this).apply {
            hint = "Minutes"
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            setText("60")
            setPadding(48, 32, 48, 32)
        }

        AlertDialog.Builder(this)
            .setTitle("Duration (minutes)")
            .setView(input)
            .setPositiveButton("Schedule") { _, _ ->
                val mins = input.text.toString().toLongOrNull()?.coerceAtLeast(1L) ?: 60L
                onDone(mins * 60_000L)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // Checks whether a live stream on the SAME provider is playing right now — a fresh recording
    // on that provider will very likely collide with the account's connection limit exactly like
    // two overlapping recordings do, but this case was previously unchecked since the DB-backed
    // overlap query only ever compares against other scheduled recordings.
    private suspend fun confirmNoLiveConflict(targetServerIndex: Int): Boolean {
        val activeIndex = prefs.livePlaybackActiveServerIndex.first() ?: return true
        if (activeIndex != targetServerIndex) return true
        return kotlinx.coroutines.suspendCancellableCoroutine<Boolean> { cont ->
            AlertDialog.Builder(this@RecordingSchedulerActivity)
                .setTitle("Live Channel Playing")
                .setMessage(
                    "You're currently watching a live channel on this same provider. If your " +
                        "plan only allows one stream at a time, starting this recording will " +
                        "likely fail. Schedule anyway?"
                )
                .setPositiveButton("Schedule Anyway") { _, _ -> cont.resume(true) {} }
                .setNegativeButton("Cancel") { _, _ -> cont.resume(false) {} }
                .setOnCancelListener { cont.resume(false) {} }
                .show()
        }
    }

    private fun scheduleRecording(channel: ChannelEntity, requestedStartMs: Long, requestedDurationMs: Long) {
        val startMs = requestedStartMs - PRE_ROLL_MS
        val durationMs = requestedDurationMs + PRE_ROLL_MS + POST_ROLL_MS
        lifecycleScope.launch {
            if (!confirmNoLiveConflict(-1)) return@launch
            val overlapping = try { repository.getOverlappingRecordings(startMs, durationMs) } catch (e: Exception) { com.iptvapp.util.rethrowIfCancelled(e); emptyList() }
            if (overlapping.isNotEmpty()) {
                // Most Xtream plans allow only one simultaneous stream, so two recordings
                // scheduled at overlapping times will very likely just fail each other
                // silently — worth a heads-up before committing rather than discovering it
                // after the fact via two empty/failed recordings.
                val names = overlapping.joinToString(", ") { it.channelName }
                val proceed = kotlinx.coroutines.suspendCancellableCoroutine<Boolean> { cont ->
                    AlertDialog.Builder(this@RecordingSchedulerActivity)
                        .setTitle("Overlapping Recording")
                        .setMessage(
                            "This overlaps with a recording already scheduled for $names. " +
                                "If your provider only allows one stream at a time, one of these " +
                                "recordings will likely fail. Schedule anyway?"
                        )
                        .setPositiveButton("Schedule Anyway") { _, _ -> cont.resume(true) {} }
                        .setNegativeButton("Cancel") { _, _ -> cont.resume(false) {} }
                        .setOnCancelListener { cont.resume(false) {} }
                        .show()
                }
                if (!proceed) return@launch
            }
            // Asked for and agreed to: saved with its alarm even if this screen is closed meanwhile.
            // Cut off between the two, it stayed in the list as scheduled and never started.
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                try {
                    val streamUrl = repository.getLiveStreamUrlForRecording(channel.streamId)
                    val outputTarget = createOutputTarget(channel, startMs)
                    // Best-effort program title at the actual requested time (not the pre-roll-shifted
                    // startMs) — this is the only identity a recording gets beyond its channel name,
                    // used later to scrobble the right title to Trakt on playback.
                    val programTitle = try {
                        database.epgDao().getNowPlaying(channel.streamId)?.title
                    } catch (_: Exception) { null }

                    val recording = RecordingEntity(
                        streamId = channel.streamId,
                        channelName = channel.name,
                        scheduledStartMs = startMs,
                        durationMs = durationMs,
                        outputPath = outputTarget,
                        programTitle = programTitle
                    )

                    val id = database.recordingDao().insert(recording).toInt()
                    com.iptvapp.service.RecordingUrls.put(applicationContext, id, streamUrl)

                    scheduleRecordingAlarm(recordingId = id, startMs = startMs)

                    Toast.makeText(
                        this@RecordingSchedulerActivity,
                        "Scheduled: ${channel.name} at ${dateFmt.format(Date(startMs))}",
                        Toast.LENGTH_LONG
                    ).show()
                } catch (e: Exception) {
                    Toast.makeText(
                        this@RecordingSchedulerActivity,
                        "Could not schedule recording: ${e.message}",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    // Mirrors scheduleRecording(ChannelEntity, ...) above exactly, just sourcing the URL from
    // the merged-channel repository call and recording serverIndex on the RecordingEntity so
    // observeActive/retryRecording can disambiguate this streamId from a primary/other-server
    // channel that happens to reuse the same numeric id.
    private fun scheduleMergedRecording(channel: com.iptvapp.data.local.entities.MergedChannelEntity, requestedStartMs: Long, requestedDurationMs: Long) {
        val startMs = requestedStartMs - PRE_ROLL_MS
        val durationMs = requestedDurationMs + PRE_ROLL_MS + POST_ROLL_MS
        lifecycleScope.launch {
            if (!confirmNoLiveConflict(channel.serverIndex)) return@launch
            val overlapping = try { repository.getOverlappingRecordings(startMs, durationMs) } catch (e: Exception) { com.iptvapp.util.rethrowIfCancelled(e); emptyList() }
            if (overlapping.isNotEmpty()) {
                val names = overlapping.joinToString(", ") { it.channelName }
                val proceed = kotlinx.coroutines.suspendCancellableCoroutine<Boolean> { cont ->
                    AlertDialog.Builder(this@RecordingSchedulerActivity)
                        .setTitle("Overlapping Recording")
                        .setMessage(
                            "This overlaps with a recording already scheduled for $names. " +
                                "If your provider only allows one stream at a time, one of these " +
                                "recordings will likely fail. Schedule anyway?"
                        )
                        .setPositiveButton("Schedule Anyway") { _, _ -> cont.resume(true) {} }
                        .setNegativeButton("Cancel") { _, _ -> cont.resume(false) {} }
                        .setOnCancelListener { cont.resume(false) {} }
                        .show()
                }
                if (!proceed) return@launch
            }
            // Asked for and agreed to: saved with its alarm even if this screen is closed meanwhile.
            // Cut off between the two, it stayed in the list as scheduled and never started.
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                try {
                    val streamUrl = repository.getMergedLiveStreamUrlForRecording(channel.serverIndex, channel.streamId)
                    val outputTarget = createOutputTarget(channel.name, startMs)
                    val programTitle = try {
                        database.epgDao().getNowPlaying(channel.streamId, channel.serverIndex)?.title
                    } catch (_: Exception) { null }

                    val recording = RecordingEntity(
                        streamId = channel.streamId,
                        serverIndex = channel.serverIndex,
                        channelName = channel.name,
                        scheduledStartMs = startMs,
                        durationMs = durationMs,
                        outputPath = outputTarget,
                        programTitle = programTitle
                    )

                    val id = database.recordingDao().insert(recording).toInt()
                    com.iptvapp.service.RecordingUrls.put(applicationContext, id, streamUrl)

                    scheduleRecordingAlarm(recordingId = id, startMs = startMs)

                    Toast.makeText(
                        this@RecordingSchedulerActivity,
                        "Scheduled: ${channel.name} at ${dateFmt.format(Date(startMs))}",
                        Toast.LENGTH_LONG
                    ).show()
                } catch (e: Exception) {
                    Toast.makeText(
                        this@RecordingSchedulerActivity,
                        "Could not schedule recording: ${e.message}",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    private suspend fun createOutputTarget(channel: ChannelEntity, startMs: Long): String =
        createOutputTarget(channel.name, startMs)

    private suspend fun createOutputTarget(channelName: String, startMs: Long): String =
        com.iptvapp.service.RecordingTargets.create(this, prefs, channelName, startMs)
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        startFromNotification(intent)
    }

    // "Recording not started" notification: Android refused to start it in the background. This
    // screen is in front now, so it can start it (RecordingStarter checks the id against the schedule).
    private fun startFromNotification(intent: Intent?) {
        val id = intent?.getIntExtra(RecordingNotifications.EXTRA_START_RECORDING_ID, -1) ?: -1
        if (id < 0) return
        val resume = intent?.getBooleanExtra(RecordingAlarms.EXTRA_RESUME, false) ?: false
        intent?.removeExtra(RecordingNotifications.EXTRA_START_RECORDING_ID)
        RecordingNotifications.cancel(this, id)
        RecordingStarter.startFromScreen(this, database, repository, id, resume)
    }

    // The alarm carries only the id; when it fires, RecordingStarter looks up the stream saved at
    // scheduling (RecordingUrls) and the time left, and RecordingRecovery sets it again after a reboot.
    private fun scheduleRecordingAlarm(recordingId: Int, startMs: Long) {
        // Starting now: this screen is in front, so Android lets the recording start directly.
        if (startMs <= System.currentTimeMillis() + 3000L) {
            RecordingStarter.startFromScreen(this, database, repository, recordingId)
            return
        }

        // Without exact alarms (Android 12+) the recording may start late, and Android may not let
        // it start in the background at all — then a notification asks for a tap.
        if (!RecordingAlarms.canScheduleExact(this) && !isDestroyed) {
            AlertDialog.Builder(this)
                .setTitle("Allow Alarms & Reminders")
                .setMessage(
                    "Without it, Android may start scheduled recordings late, or only after you tap a " +
                        "notification. Tap Allow to turn it on for MKTV."
                )
                .setPositiveButton("Allow") { _, _ ->
                    runCatching {
                        startActivity(Intent(android.provider.Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:$packageName")))
                    }
                }
                .setNegativeButton("Continue Anyway", null)
                .show()
        }
        RecordingAlarms.schedule(this, recordingId, startMs)
    }

    private fun cancelRecordingAlarm(recordingId: Int) = RecordingAlarms.cancel(this, recordingId)

    inner class RecordingAdapter(
        private val onDelete: (RecordingEntity) -> Unit,
        private val onRename: (RecordingEntity) -> Unit = {},
        private val onRetry: (RecordingEntity) -> Unit = {},
        private val onTrimPadding: (RecordingEntity) -> Unit = {},
        private val onTraktCollect: (RecordingEntity) -> Unit = {},
        private val onCommercials: (RecordingEntity) -> Unit = {}
    ) : RecyclerView.Adapter<RecordingAdapter.VH>() {

        private var items: List<RecordingEntity> = emptyList()
        // Most users don't use Trakt at all — the collection button only makes sense to show
        // once connected, so this stays false (button stays gone) until the Activity observes
        // traktManager.isConnected and calls setTraktConnected.
        private var traktConnected = false

        fun submitList(list: List<RecordingEntity>) {
            items = list
            notifyDataSetChanged()
        }

        fun setTraktConnected(connected: Boolean) {
            if (traktConnected == connected) return
            traktConnected = connected
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val b = ItemRecordingBinding.inflate(layoutInflater, parent, false)
            return VH(b)
        }

        override fun onBindViewHolder(holder: VH, position: Int) = holder.bind(items[position])
        override fun getItemCount() = items.size

        inner class VH(private val b: ItemRecordingBinding) : RecyclerView.ViewHolder(b.root) {
            fun bind(rec: RecordingEntity) {
                b.tvRecChannel.text = rec.channelName
                val durMin = rec.durationMs / 60_000
                val sizeLabel = RecordingFileUtils.sizeLabel(b.root.context, rec.outputPath)
                val sizeSuffix = if (sizeLabel.isNotEmpty()) " - $sizeLabel" else ""
                // Previously a FAILED recording just said "FAILED" with no explanation — most
                // commonly confusing when it was actually a single-connection-plan conflict with
                // another recording/live session. See RecordingService.classifyFailureReason.
                val reasonSuffix = if (rec.status == "FAILED" && !rec.failureReason.isNullOrBlank()) "\n${rec.failureReason}" else ""
                val commercial = com.iptvapp.util.CommercialStore.noteStatus(b.root.context, rec.id, rec.status == "DONE")
                val commercialSuffix = if (commercial.isNotEmpty()) "\n$commercial" else ""
                b.tvRecDetails.text = "${dateFmt.format(Date(rec.scheduledStartMs))} - ${durMin}min$sizeSuffix$reasonSuffix$commercialSuffix"
                b.tvRecStatus.text = rec.status

                val (bg, fg) = when (rec.status) {
                    "RECORDING"   -> 0x33FF4444.toInt() to 0xFFFF4444.toInt()
                    "COMPRESSING" -> 0x33AF52DE.toInt() to 0xFFAF52DE.toInt()
                    "DONE"        -> 0x3300CC66.toInt() to 0xFF00CC66.toInt()
                    "FAILED"      -> 0x33FF8800.toInt() to 0xFFFF8800.toInt()
                    else          -> 0x33008CFF.toInt() to 0xFF008CFF.toInt()
                }

                b.tvRecStatus.setBackgroundColor(bg)
                b.tvRecStatus.setTextColor(fg)
                if (b.ivCineRec != null) cineRow(b, rec)
                b.btnDelete.setOnClickListener { onDelete(rec) }
                b.root.setOnLongClickListener { onRename(rec); true }

                if (rec.status == "DONE") {
                    b.btnPlay.visibility = View.VISIBLE
                    b.btnPlay.setOnClickListener { playFile(rec) }
                    b.btnCommercials.visibility = View.VISIBLE
                    b.btnCommercials.setOnClickListener { onCommercials(rec) }
                    b.btnShare.visibility = View.VISIBLE
                    b.btnShare.setOnClickListener { shareFile(rec.outputPath) }
                    b.btnTrimPadding.visibility = View.VISIBLE
                    b.btnTrimPadding.setOnClickListener { onTrimPadding(rec) }
                    b.btnTraktCollect.visibility = if (traktConnected) View.VISIBLE else View.GONE
                    b.btnTraktCollect.setOnClickListener { onTraktCollect(rec) }
                } else {
                    b.btnPlay.visibility = View.GONE
                    b.btnCommercials.visibility = View.GONE
                    b.btnShare.visibility = View.GONE
                    b.btnTrimPadding.visibility = View.GONE
                    b.btnTraktCollect.visibility = View.GONE
                }

                if (rec.status == "FAILED") {
                    b.btnRetry.visibility = View.VISIBLE
                    b.btnRetry.setOnClickListener { onRetry(rec) }
                } else {
                    b.btnRetry.visibility = View.GONE
                }
            }
        }
    }

    // A phone in Cinematic: the show's picture, else the channel's logo. Looked up once for each.
    private val cinePictures = HashMap<Int, Pair<String?, String?>>()

    private fun cineRow(b: ItemRecordingBinding, rec: RecordingEntity) {
        val details = b.tvRecDetails.text.toString()
        fun show(found: Pair<String?, String?>?) = com.iptvapp.ui.cinematic.CineListRows.recording(b, rec, details, found?.first, found?.second)
        show(cinePictures[rec.id])
        if (cinePictures.containsKey(rec.id)) return
        b.root.tag = rec.id
        lifecycleScope.launch {
            val icon = if (rec.serverIndex == -1) repository.getChannelById(rec.streamId)?.streamIcon
                else repository.getMergedChannelByIndexAndId(rec.serverIndex, rec.streamId)?.streamIcon
            val art = rec.programTitle?.takeIf { it.isNotBlank() && !prefs.kidsSafeModeNow() }?.let { title ->
                try { com.iptvapp.ui.cinematic.CineArt.forProgram(repository, database, title) } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    null
                }
            }
            cinePictures[rec.id] = icon to (art?.wide ?: art?.poster)
            if (b.root.tag == rec.id) show(cinePictures[rec.id])
        }
    }

    private fun playFile(rec: RecordingEntity) = com.iptvapp.util.RecordingFileUtils.playInApp(this, rec)

    private fun shareFile(path: String) = com.iptvapp.util.RecordingFileUtils.shareFile(this, path)
}