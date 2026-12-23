package com.iptvapp.ui.recordings

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.view.KeyEvent
import android.view.LayoutInflater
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
import com.iptvapp.databinding.ActivityTvRecordingBinding
import com.iptvapp.databinding.ItemTvPickerBinding
import com.iptvapp.databinding.ItemTvRecordingRowBinding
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
class TvRecordingActivity : com.iptvapp.ui.MktvActivity() {

    companion object {
        // Mirrors RecordingSchedulerActivity's prefill extras — lets PlayerActivity's Record
        // button jump straight to date/duration for an already-known channel on TV too, instead
        // of only ever supporting this one-tap flow on phone.
        const val EXTRA_PREFILL_STREAM_ID = "prefill_stream_id"
        const val EXTRA_PREFILL_START_MS = "prefill_start_ms"
        const val EXTRA_PREFILL_DURATION_MS = "prefill_duration_ms"
        const val EXTRA_PREFILL_SERVER_INDEX = "prefill_server_index"
        const val EXTRA_PREFILL_MERGED_STREAM_ID = "prefill_merged_stream_id"
        private const val FAVORITES_CATEGORY_ID = "__favorites__"
        // A second synthetic category tile, alongside "★ FAVORITES", drilling into a flat list
        // built from the combined (primary + every other provider) favorites list instead of
        // primary-only ChannelEntity.isFavorite — recording for other providers is scoped to
        // already-favorited channels (confirmed with the user), same reasoning as the phone picker.
        private const val OTHER_PROVIDERS_CATEGORY_ID = "__other_provider_favorites__"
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

    private lateinit var binding: ActivityTvRecordingBinding

    private enum class Step { LIST, CATEGORY, CHANNEL }
    private var step = Step.LIST

    private var allCategories: List<CategoryEntity> = emptyList()
    private var allChannels: List<ChannelEntity> = emptyList()
    private var epgNowMap: Map<Int, String> = emptyMap()

    private var currentChannels: List<ChannelEntity> = emptyList()
    private var selectedChannel: ChannelEntity? = null

    private val dateFmt = SimpleDateFormat("MMM d, HH:mm", Locale.getDefault())

    private var currentFavorites: List<com.iptvapp.ui.home.CombinedFavorite> = emptyList()
    private var selectedFavorite: com.iptvapp.ui.home.CombinedFavorite? = null

    private var allRecordings: List<RecordingEntity> = emptyList()
    private var showingScheduleView = false
    private var dayOffset = 0
    private val dayLabelFmt = SimpleDateFormat("EEEE, MMM d", Locale.getDefault())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityTvRecordingBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setupRecordingsList()
        setupSearch()
        setupButtons()
        loadData()
        showStep(Step.LIST)
        handlePrefill()
    }

    private fun handlePrefill() {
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
                Toast.makeText(this@TvRecordingActivity, "That show has already ended", Toast.LENGTH_LONG).show()
            } else             lifecycleScope.launch {
                val channel = repository.getMergedChannelByIndexAndId(prefillServerIndex, prefillMergedStreamId)
                if (channel == null) {
                    Toast.makeText(this@TvRecordingActivity, "Channel not found", Toast.LENGTH_SHORT).show()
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
                Toast.makeText(this@TvRecordingActivity, "That show has already ended", Toast.LENGTH_LONG).show()
            } else             lifecycleScope.launch {
                val channel = database.channelDao().getAllChannels().first()
                    .firstOrNull { it.streamId == prefillStreamId }
                if (channel == null) {
                    Toast.makeText(this@TvRecordingActivity, "Channel not found", Toast.LENGTH_SHORT).show()
                    return@launch
                }
                scheduleRecording(channel, prefillStartMs, prefillDurationMs)
            }
        }
    }

    private fun setupSearch() {
        binding.etSearchCategory.addTextChangedListener(object : android.text.TextWatcher {
            override fun afterTextChanged(s: android.text.Editable) = rebuildCategoryList(s.toString())
            override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) {}
        })
        binding.etSearchChannel.addTextChangedListener(object : android.text.TextWatcher {
            override fun afterTextChanged(s: android.text.Editable) = rebuildChannelList(s.toString())
            override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) {}
        })
    }

    private fun loadData() {
        lifecycleScope.launch {
            allCategories = database.categoryDao().getCategoriesByType("live").first()
                .filter { it.categoryName.startsWith("US|", ignoreCase = true) }
            val usCategoryIds = allCategories.map { it.categoryId }.toSet()
            allChannels = database.channelDao().getAllChannels().first()
                .filter { it.categoryId in usCategoryIds }
            val nowSec = System.currentTimeMillis() / 1000L
            epgNowMap = database.epgDao().getCurrentlyAiring(nowSec)
                .associate { it.streamId to it.title }
        }

        lifecycleScope.launch { cleanupStaleRecordings() }

        lifecycleScope.launch {
            CommercialUi.watchLibrary(this@TvRecordingActivity) {
                (binding.rvRecordings.adapter as? RecordingListAdapter)?.notifyDataSetChanged()
            }
            database.recordingDao().getAll().collect { list ->
                allRecordings = list
                (binding.rvRecordings.adapter as? RecordingListAdapter)?.submitList(list)
                binding.tvEmpty.visibility = if (list.isEmpty() && !showingScheduleView) View.VISIBLE else View.GONE
                if (showingScheduleView) refreshScheduleView()
            }
        }
    }

    private fun showRecordingStorageSettingsDialog() {
        val container = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(48, 24, 48, 0)
        }
        val folderLabel = android.widget.TextView(this).apply {
            text = "Folder name (under Movies/)"
            setTextColor(getColor(com.iptvapp.R.color.rack_text))
        }
        val folderInput = EditText(this).apply {
            setPadding(0, 16, 0, 24)
        }
        val retentionLabel = android.widget.TextView(this).apply {
            text = "Auto-delete recordings after"
            setTextColor(getColor(com.iptvapp.R.color.rack_text))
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
                    com.iptvapp.worker.BackgroundWork.applyRecordingCleanup(this@TvRecordingActivity, days)
                    Toast.makeText(this@TvRecordingActivity, "New recordings will save to Movies/$folderName", Toast.LENGTH_SHORT).show()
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

    /** If RecordingService got killed mid-recording (common on TV boxes under memory
     * pressure), the DB row is stuck at "RECORDING" forever since onDestroy never ran
     * to mark it FAILED. Sweep anything whose window has clearly passed. */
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
                            contentResolver.delete(android.net.Uri.parse(rec.outputPath), null, null)
                        } else {
                            java.io.File(rec.outputPath).delete()
                        }
                    }
                    database.recordingDao().updateStatus(rec.id, "FAILED")
                } else {
                    database.recordingDao().updateStatus(rec.id, "DONE")
                }
            }
    }

    private fun setupRecordingsList() {
        binding.rvRecordings.layoutManager = LinearLayoutManager(this)
        binding.rvRecordings.adapter = RecordingListAdapter(
            onPlay = { rec -> playFile(rec) },
            onShare = { rec -> shareFile(rec.outputPath) },
            onDelete = { rec -> showDeleteRecordingDialog(rec) },
            onRename = { rec ->
                val input = android.widget.EditText(this).apply {
                    setText(rec.channelName)
                    setSelection(text.length)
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
            },
            onRetry = { rec -> retryRecording(rec) },
            onTrimPadding = { rec -> showTrimPaddingDialog(rec) },
            onTraktCollect = { rec -> addRecordingToTraktCollection(rec) },
            onCommercials = { rec ->
                CommercialUi.showRecording(this, rec) {
                    (binding.rvRecordings.adapter as? RecordingListAdapter)?.notifyDataSetChanged()
                }
            }
        )
        val adapter = binding.rvRecordings.adapter as RecordingListAdapter
        lifecycleScope.launch {
            traktManager.isConnected.collect { adapter.setTraktConnected(it) }
        }
    }

    private fun addRecordingToTraktCollection(rec: RecordingEntity) {
        lifecycleScope.launch {
            val ok = traktManager.addRecordingToCollection(rec.programTitle ?: rec.channelName)
            Toast.makeText(
                this@TvRecordingActivity,
                if (ok) "Added to Trakt collection" else "Couldn't add to Trakt collection",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    // Same ~20s pre-roll/post-roll trim as the phone Recording Scheduler — see
    // RecordingSchedulerActivity.showTrimPaddingDialog / RecordingTrimmer kdoc for why this is a
    // full re-encode (not instant) and not frame-exact.
    private fun showTrimPaddingDialog(rec: RecordingEntity) {
        AlertDialog.Builder(this)
            .setTitle("Remove Padding?")
            .setMessage("Cuts the ~20 seconds of extra buffer from the start and end of \"${rec.channelName}\". This re-encodes the file and replaces it — it can't be undone.")
            .setPositiveButton("Remove Padding") { _, _ ->
                lifecycleScope.launch {
                    Toast.makeText(this@TvRecordingActivity, "Removing padding…", Toast.LENGTH_SHORT).show()
                    val ok = com.iptvapp.util.RecordingTrimmer.removePadding(this@TvRecordingActivity, database, rec)
                    Toast.makeText(
                        this@TvRecordingActivity,
                        if (ok) "Padding removed" else "Couldn't trim this recording",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun playFile(rec: RecordingEntity) = com.iptvapp.util.RecordingFileUtils.playInApp(this, rec)

    private suspend fun deleteRecordingRow(rec: RecordingEntity) {
        database.recordingDao().delete(rec)
        com.iptvapp.util.CommercialStore.onRecordingDeleted(this, rec.id)
    }

    override fun onResume() {
        super.onResume()
        if (::binding.isInitialized) {
            (binding.rvRecordings.adapter as? RecordingListAdapter)?.notifyDataSetChanged()
        }
    }

    private fun shareFile(path: String) = com.iptvapp.util.RecordingFileUtils.shareFile(this, path)

    // "Remove from list" and "delete the actual file from device storage" are two different
    // user intents — a completed recording's file can be large, so deleting it should be an
    // explicit choice, not an automatic side effect of removing the row from this screen.
    private fun showDeleteRecordingDialog(rec: RecordingEntity) {
        val canDeleteFile = rec.status == "DONE" || rec.status == "FAILED"
        AlertDialog.Builder(this)
            .setTitle("Delete Recording?")
            .setMessage("${rec.channelName}\n${dateFmt.format(Date(rec.scheduledStartMs))}")
            .also { builder ->
                if (canDeleteFile) {
                    builder.setPositiveButton("Delete + Remove File") { _, _ ->
                        lifecycleScope.launch {
                            cancelAlarm(rec.id)
                            com.iptvapp.util.RecordingFileUtils.deleteFile(this@TvRecordingActivity, rec.outputPath)
                            deleteRecordingRow(rec)
                        }
                    }
                    builder.setNeutralButton("Remove from List Only") { _, _ ->
                        lifecycleScope.launch {
                            cancelAlarm(rec.id)
                            deleteRecordingRow(rec)
                        }
                    }
                } else {
                    builder.setPositiveButton("Delete") { _, _ ->
                        lifecycleScope.launch {
                            cancelAlarm(rec.id)
                            deleteRecordingRow(rec)
                        }
                    }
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
                    Toast.makeText(this@TvRecordingActivity, "Channel no longer available", Toast.LENGTH_SHORT).show()
                    return@launch
                }
                deleteRecordingRow(rec)
                scheduleRecording(channel, System.currentTimeMillis(), rec.durationMs)
            } else {
                val channel = repository.getMergedChannelByIndexAndId(rec.serverIndex, rec.streamId)
                if (channel == null) {
                    Toast.makeText(this@TvRecordingActivity, "Channel no longer available", Toast.LENGTH_SHORT).show()
                    return@launch
                }
                deleteRecordingRow(rec)
                scheduleMergedRecording(channel, System.currentTimeMillis(), rec.durationMs)
            }
        }
    }

    private fun setupButtons() {
        binding.btnAddNew.setOnClickListener { showStep(Step.CATEGORY) }
        binding.btnCatBack.setOnClickListener { showStep(Step.LIST) }
        binding.btnChanBack.setOnClickListener { showStep(Step.CATEGORY) }
        binding.btnToggleScheduleView.setOnClickListener { toggleScheduleView() }
        binding.btnRecordingStorageSettings.setOnClickListener { showRecordingStorageSettingsDialog() }
        binding.btnCommercialDetection.setOnClickListener { CommercialUi.showSettings(this) }
        binding.btnDayPrev.setOnClickListener { dayOffset -= 1; refreshScheduleView() }
        binding.btnDayNext.setOnClickListener { dayOffset += 1; refreshScheduleView() }
        binding.dayScheduleView.onBlockClick = { rec -> onScheduleBlockClick(rec) }
        binding.dayScheduleView.onBlockLongClick = { rec ->
            val input = android.widget.EditText(this).apply {
                setText(rec.channelName)
                setSelection(text.length)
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
    }

    private fun rebuildCategoryList(query: String) {
        val q = query.trim().lowercase()
        val favoriteChannels = allChannels.filter { it.isFavorite }

        val items = mutableListOf<PickerItem>()
        if (favoriteChannels.isNotEmpty() && (q.isEmpty() || "favorites".contains(q))) {
            items.add(PickerItem(FAVORITES_CATEGORY_ID, "★ FAVORITES", "${favoriteChannels.size} channels"))
        }
        if (q.isEmpty() || "other provider".contains(q) || "favorites".contains(q)) {
            items.add(PickerItem(OTHER_PROVIDERS_CATEGORY_ID, "★ OTHER PROVIDERS", "Favorited elsewhere"))
        }
        items.addAll(
            allCategories
                .filter { q.isEmpty() || it.categoryName.lowercase().contains(q) }
                .map {
                    val count = allChannels.count { ch -> ch.categoryId == it.categoryId }
                    PickerItem(it.categoryId, it.categoryName.removePrefix("US|").trim(), "$count channels")
                }
        )

        binding.rvCategories.adapter = PickerAdapter(items) { item ->
            binding.tvChanCategoryName.text = item.name
            if (item.id == OTHER_PROVIDERS_CATEGORY_ID) {
                lifecycleScope.launch {
                    currentFavorites = repository.getMergedAllFavorites().first().map {
                        com.iptvapp.ui.home.CombinedFavorite.Merged(it)
                    }
                    binding.etSearchChannel.setText("")
                    rebuildOtherProvidersChannelList("")
                    showStep(Step.CHANNEL)
                }
                return@PickerAdapter
            }
            currentChannels = if (item.id == FAVORITES_CATEGORY_ID) {
                favoriteChannels
            } else {
                allChannels.filter { it.categoryId == item.id }
            }
            binding.etSearchChannel.setText("")
            rebuildChannelList("")
            showStep(Step.CHANNEL)
        }
    }

    private fun rebuildChannelList(query: String) {
        val q = query.trim().lowercase()
        val filtered = currentChannels.filter { q.isEmpty() || it.name.lowercase().contains(q) }
        binding.rvChannels.adapter = PickerAdapter(
            items = filtered.map { PickerItem(it.streamId.toString(), it.name, epgNowMap[it.streamId]) }
        ) { chanItem ->
            selectedChannel = filtered.first { it.streamId.toString() == chanItem.id }
            promptDateTimeAndSchedule()
        }
    }

    // "Other Providers" branch of the Favorites category — same shape as rebuildChannelList,
    // just sourced from currentFavorites (CombinedFavorite.Merged only; primary favorites are
    // already reachable via the normal ★ FAVORITES tile) instead of allChannels.
    private fun rebuildOtherProvidersChannelList(query: String) {
        val q = query.trim().lowercase()
        val filtered = currentFavorites.filter { q.isEmpty() || it.name.lowercase().contains(q) }
        binding.rvChannels.adapter = PickerAdapter(
            items = filtered.map { PickerItem(it.id, "${it.name} · ${it.serverNickname}", null) }
        ) { chanItem ->
            selectedFavorite = filtered.first { it.id == chanItem.id }
            promptDateTimeAndScheduleMerged()
        }
    }

    private fun promptDateTimeAndScheduleMerged() {
        val fav = selectedFavorite as? com.iptvapp.ui.home.CombinedFavorite.Merged ?: return
        val now = Calendar.getInstance()
        DatePickerDialog(this, { _, year, month, day ->
            TimePickerDialog(this, { _, hour, minute ->
                val cal = Calendar.getInstance()
                cal.set(year, month, day, hour, minute, 0)
                cal.set(Calendar.MILLISECOND, 0)
                pickDuration { durationMs -> scheduleMergedRecording(fav.channel, cal.timeInMillis, durationMs) }
            }, now.get(Calendar.HOUR_OF_DAY), now.get(Calendar.MINUTE), false).show()
        }, now.get(Calendar.YEAR), now.get(Calendar.MONTH), now.get(Calendar.DAY_OF_MONTH)).show()
    }

    private fun promptDateTimeAndSchedule() {
        val ch = selectedChannel ?: return
        val now = Calendar.getInstance()
        DatePickerDialog(this, { _, year, month, day ->
            TimePickerDialog(this, { _, hour, minute ->
                val cal = Calendar.getInstance()
                cal.set(year, month, day, hour, minute, 0)
                cal.set(Calendar.MILLISECOND, 0)
                pickDuration { durationMs -> scheduleRecording(ch, cal.timeInMillis, durationMs) }
            }, now.get(Calendar.HOUR_OF_DAY), now.get(Calendar.MINUTE), false).show()
        }, now.get(Calendar.YEAR), now.get(Calendar.MONTH), now.get(Calendar.DAY_OF_MONTH)).show()
    }

    private fun pickDuration(onDone: (Long) -> Unit) {
        val input = EditText(this).apply {
            hint = "Minutes"
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            setText("60")
            setTextColor(getColor(com.iptvapp.R.color.rack_text))
            setHintTextColor(getColor(com.iptvapp.R.color.rack_text_muted))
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

    private fun showStep(s: Step) {
        step = s
        binding.stepList.visibility     = if (s == Step.LIST)     View.VISIBLE else View.GONE
        binding.stepCategory.visibility = if (s == Step.CATEGORY) View.VISIBLE else View.GONE
        binding.stepChannel.visibility  = if (s == Step.CHANNEL)  View.VISIBLE else View.GONE

        when (s) {
            Step.LIST -> {
                binding.btnAddNew.requestFocus()
            }
            Step.CATEGORY -> {
                binding.rvCategories.layoutManager = LinearLayoutManager(this)
                binding.etSearchCategory.setText("")
                rebuildCategoryList("")
                binding.rvCategories.requestFocus()
            }
            Step.CHANNEL -> {
                binding.rvChannels.layoutManager = LinearLayoutManager(this)
                binding.rvChannels.requestFocus()
            }
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            when (step) {
                Step.LIST     -> finish()
                Step.CATEGORY -> showStep(Step.LIST)
                Step.CHANNEL  -> showStep(Step.CATEGORY)
            }
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    // Checks whether a live stream on the SAME provider is playing right now — mirrors the
    // phone scheduler's identical check (RecordingSchedulerActivity.confirmNoLiveConflict).
    private suspend fun confirmNoLiveConflict(targetServerIndex: Int): Boolean {
        val activeIndex = prefs.livePlaybackActiveServerIndex.first() ?: return true
        if (activeIndex != targetServerIndex) return true
        return kotlinx.coroutines.suspendCancellableCoroutine<Boolean> { cont ->
            androidx.appcompat.app.AlertDialog.Builder(this@TvRecordingActivity)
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
            // Most Xtream plans allow only one simultaneous stream, so two recordings
            // scheduled at overlapping times will very likely just fail each other silently —
            // worth a heads-up before committing, same check as the phone scheduler.
            val overlapping = try { repository.getOverlappingRecordings(startMs, durationMs) } catch (e: Exception) { com.iptvapp.util.rethrowIfCancelled(e); emptyList() }
            if (overlapping.isNotEmpty()) {
                val names = overlapping.joinToString(", ") { it.channelName }
                val proceed = kotlinx.coroutines.suspendCancellableCoroutine<Boolean> { cont ->
                    androidx.appcompat.app.AlertDialog.Builder(this@TvRecordingActivity)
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
                    scheduleAlarm(id, startMs)

                    Toast.makeText(
                        this@TvRecordingActivity,
                        "Scheduled: ${channel.name} at ${dateFmt.format(Date(startMs))}",
                        Toast.LENGTH_LONG
                    ).show()
                    showStep(Step.LIST)
                } catch (e: Exception) {
                    Toast.makeText(this@TvRecordingActivity, "Error: ${e.message}", Toast.LENGTH_LONG).show()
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
                    androidx.appcompat.app.AlertDialog.Builder(this@TvRecordingActivity)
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
                    scheduleAlarm(id, startMs)

                    Toast.makeText(
                        this@TvRecordingActivity,
                        "Scheduled: ${channel.name} at ${dateFmt.format(Date(startMs))}",
                        Toast.LENGTH_LONG
                    ).show()
                    showStep(Step.LIST)
                } catch (e: Exception) {
                    Toast.makeText(this@TvRecordingActivity, "Error: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private suspend fun createOutputTarget(channel: ChannelEntity, startMs: Long): String =
        createOutputTarget(channel.name, startMs)

    private suspend fun createOutputTarget(channelName: String, startMs: Long): String {
        val safeName = channelName.replace(Regex("[^a-zA-Z0-9 _-]"), "_")
        val fileName = "${safeName}_${startMs}.ts"
        val folderName = prefs.recordingFolderName.first()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, fileName)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp2t")
                put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/$folderName")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
            val uri = contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
            if (uri != null) return uri.toString()
        }
        val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES), folderName)
        dir.mkdirs()
        return File(dir, fileName).absolutePath
    }

    // Same as the phone scheduler: the alarm carries only the id (RecordingStarter looks up the rest
    // when it fires; RecordingRecovery sets it again after a reboot).
    private fun scheduleAlarm(recordingId: Int, startMs: Long) {
        if (startMs <= System.currentTimeMillis() + 3000L) {
            com.iptvapp.service.RecordingStarter.startFromScreen(this, database, repository, recordingId)
            return
        }
        com.iptvapp.service.RecordingAlarms.schedule(this, recordingId, startMs)
    }

    private fun cancelAlarm(recordingId: Int) = com.iptvapp.service.RecordingAlarms.cancel(this, recordingId)

    // ── Adapters ──────────────────────────────────────────────────────────────

    data class PickerItem(val id: String, val name: String, val sub: String? = null)

    inner class PickerAdapter(
        private val items: List<PickerItem>,
        private val onSelect: (PickerItem) -> Unit
    ) : RecyclerView.Adapter<PickerAdapter.VH>() {

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val b = ItemTvPickerBinding.inflate(LayoutInflater.from(parent.context), parent, false)
            return VH(b)
        }

        override fun onBindViewHolder(holder: VH, position: Int) = holder.bind(items[position])
        override fun getItemCount() = items.size

        inner class VH(private val b: ItemTvPickerBinding) : RecyclerView.ViewHolder(b.root) {
            init {
                b.root.setOnClickListener { onSelect(items[adapterPosition]) }
                b.root.setOnKeyListener { _, keyCode, event ->
                    if (event.action == KeyEvent.ACTION_DOWN &&
                        (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER)) {
                        onSelect(items[adapterPosition])
                        true
                    } else false
                }
            }

            fun bind(item: PickerItem) {
                b.tvPickerName.text = item.name
                if (item.sub != null) {
                    b.tvPickerSub.text = item.sub
                    b.tvPickerSub.visibility = View.VISIBLE
                } else {
                    b.tvPickerSub.visibility = View.GONE
                }
            }
        }
    }

    inner class RecordingListAdapter(
        private val onPlay: (RecordingEntity) -> Unit,
        private val onShare: (RecordingEntity) -> Unit,
        private val onDelete: (RecordingEntity) -> Unit,
        private val onRename: (RecordingEntity) -> Unit = {},
        private val onRetry: (RecordingEntity) -> Unit = {},
        private val onTrimPadding: (RecordingEntity) -> Unit = {},
        private val onTraktCollect: (RecordingEntity) -> Unit = {},
        private val onCommercials: (RecordingEntity) -> Unit = {}
    ) : RecyclerView.Adapter<RecordingListAdapter.VH>() {

        private var items: List<RecordingEntity> = emptyList()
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
            val b = ItemTvRecordingRowBinding.inflate(LayoutInflater.from(parent.context), parent, false)
            return VH(b)
        }

        override fun onBindViewHolder(holder: VH, position: Int) = holder.bind(items[position])
        override fun getItemCount() = items.size

        inner class VH(private val b: ItemTvRecordingRowBinding) : RecyclerView.ViewHolder(b.root) {
            init {
                b.rowRecordingMain.setOnKeyListener { _, keyCode, event ->
                    if (event.action == KeyEvent.ACTION_DOWN &&
                        (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER)) {
                        onPlay(items[bindingAdapterPosition])
                        true
                    } else false
                }
                b.rowRecordingMain.setOnClickListener { onPlay(items[bindingAdapterPosition]) }
                b.rowRecordingMain.setOnLongClickListener { onRename(items[bindingAdapterPosition]); true }
                b.btnTvRecShare.setOnClickListener { onShare(items[bindingAdapterPosition]) }
                b.btnTvRecRetry.setOnClickListener { onRetry(items[bindingAdapterPosition]) }
                b.btnTvRecTrimPadding.setOnClickListener { onTrimPadding(items[bindingAdapterPosition]) }
                b.btnTvRecTraktCollect.setOnClickListener { onTraktCollect(items[bindingAdapterPosition]) }
                b.btnTvRecDelete.setOnClickListener { onDelete(items[bindingAdapterPosition]) }
                b.btnTvRecCommercials.setOnClickListener { onCommercials(items[bindingAdapterPosition]) }
            }

            fun bind(rec: RecordingEntity) {
                b.tvRecChannel.text = rec.channelName
                val durMin = rec.durationMs / 60_000
                val sizeLabel = RecordingFileUtils.sizeLabel(b.root.context, rec.outputPath)
                val sizeSuffix = if (sizeLabel.isNotEmpty()) "  •  $sizeLabel" else ""
                val reasonSuffix = if (rec.status == "FAILED" && !rec.failureReason.isNullOrBlank()) "\n${rec.failureReason}" else ""
                val isDone = rec.status == "DONE"
                val commercial = com.iptvapp.util.CommercialStore.noteStatus(b.root.context, rec.id, isDone)
                val commercialSuffix = if (commercial.isNotEmpty()) "\n$commercial" else ""
                b.tvRecDetails.text = "${dateFmt.format(Date(rec.scheduledStartMs))}  •  ${durMin} min$sizeSuffix$reasonSuffix$commercialSuffix"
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
                if (com.iptvapp.util.AccessibilityContextWrapper.isCinematic(b.root.context)) {
                    // Waiting ones in the interface's colour, and each as a pill.
                    val own = if (fg == 0xFF008CFF.toInt()) b.root.context.getColor(com.iptvapp.R.color.brand_blue) else fg
                    b.tvRecStatus.setTextColor(own)
                    b.tvRecStatus.background = android.graphics.drawable.GradientDrawable().apply {
                        cornerRadius = 14 * b.root.resources.displayMetrics.density
                        setColor(androidx.core.graphics.ColorUtils.setAlphaComponent(own, 0x33))
                    }
                }

                b.btnTvRecShare.visibility = if (isDone) View.VISIBLE else View.GONE
                b.btnTvRecCommercials.visibility = if (isDone) View.VISIBLE else View.GONE
                b.btnTvRecTrimPadding.visibility = if (isDone) View.VISIBLE else View.GONE
                b.btnTvRecTraktCollect.visibility = if (isDone && traktConnected) View.VISIBLE else View.GONE
                b.btnTvRecRetry.visibility = if (rec.status == "FAILED") View.VISIBLE else View.GONE
                b.rowRecordingMain.isFocusable = true
                b.rowRecordingMain.isFocusableInTouchMode = false
            }
        }
    }
}
