package com.iptvapp.ui.login

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.text.Editable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextWatcher
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.textfield.TextInputLayout
import com.iptvapp.R
import com.iptvapp.data.local.PreferencesManager
import com.iptvapp.data.repository.XtreamRepository
import com.iptvapp.databinding.ActivityLoginBinding
import com.iptvapp.ui.home.HomeActivity
import com.iptvapp.ui.home.TvHomeActivity
import com.iptvapp.ui.onboarding.FeatureTourDialog
import com.iptvapp.util.CredentialParser
import com.iptvapp.util.LoginShareCode
import com.iptvapp.util.PhoneLoginServer
import com.iptvapp.util.Resource
import com.iptvapp.util.isLargeScreenDevice
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Login and first-time setup. Three panels in one card:
 * - Welcome: what MKTV needs and the ways to set it up. TV: "Set up with your phone" first (the
 *   QR + [PhoneLoginServer] page); phone: "Enter or paste login details" first. Other ways (M3U
 *   link or file, backup, receive a cast) expand in place under "Other setup options".
 * - Form: server / username / password only; nickname and guide link under "More options".
 *   Smart Paste ([CredentialParser]) reads the clipboard only when Paste is pressed.
 * - Progress: [LoginFlow]'s real stages, then Watch Live TV / Go to Home / tour.
 *
 * The sign-in itself lives in [LoginViewModel] (one at a time, survives rotation). Someone already
 * signed in never sees this screen: it goes straight to Home.
 */
@AndroidEntryPoint
class LoginActivity : com.iptvapp.ui.MktvActivity(), com.iptvapp.screensaver.ScreensaverGate.Never {
    private lateinit var binding: ActivityLoginBinding
    private val viewModel: LoginViewModel by viewModels()

    @Inject lateinit var prefs: PreferencesManager
    @Inject lateinit var repository: XtreamRepository
    @Inject lateinit var castRelay: com.iptvapp.sync.CastRelayManager

    private enum class Panel { WELCOME, FORM, PROGRESS }

    private var panel = Panel.WELCOME
    private var shown = false
    private var isTv = false
    private var importing = false

    private var castListenerRegistration: com.google.firebase.firestore.ListenerRegistration? = null
    private var castSessionCode: String? = null
    private var castConsumed = false

    // "Set up with your phone": the open session, its dialog and the dialog's status line.
    private var phoneServer: PhoneLoginServer? = null
    private var phoneDialog: AlertDialog? = null
    private var phoneStatus: TextView? = null

    private val m3uFileLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@registerForActivityResult
        lifecycleScope.launch {
            val text = try {
                contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
            } catch (_: Exception) { null }
            if (text == null) {
                showError("Couldn't open that file. Choose a playlist file (.m3u).")
                return@launch
            }
            runImport { repository.importM3uFromText(text) }
        }
    }

    private val roostLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val d = result.data?.takeIf { result.resultCode == RESULT_OK } ?: return@registerForActivityResult
        // Checked there already; signing in from here loads the channels and finishes setup as usual.
        fillForm(d.getStringExtra(com.iptvapp.ui.roost.ConnectRoostActivity.HOME).orEmpty(), d.getStringExtra(com.iptvapp.ui.roost.ConnectRoostActivity.USERNAME).orEmpty(),
            d.getStringExtra(com.iptvapp.ui.roost.ConnectRoostActivity.PASSWORD).orEmpty())
        if (binding.etNickname.text.isNullOrBlank()) binding.etNickname.setText("Roost")
        attemptLogin()
    }

    private val qrScanLauncher = registerForActivityResult(ScanContract()) { result ->
        val text = result.contents ?: return@registerForActivityResult
        if (!applyShareCode(text)) {
            Snackbar.make(binding.root, "That isn't an MKTV login code. On the other device: Settings, then Share login.", Snackbar.LENGTH_LONG).show()
        } else {
            // Scanned on purpose here, so sign straight in. (A link opened from outside the app only
            // fills the form: nothing should switch someone's login without them pressing Connect.)
            attemptLogin()
        }
    }

    private val cameraPermissionLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) launchQrScanner() else {
            Snackbar.make(binding.root, "MKTV needs the camera to scan the code", Snackbar.LENGTH_LONG).show()
        }
    }

    // A backup file: signs in with ITS saved login, then restores its settings and favorites
    // before the channels load (LoginViewModel.login's backupUri). The only way a backup is
    // restored from this screen — there's no "restore?" question after a normal sign-in.
    private val restoreFromBackupLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@registerForActivityResult
        lifecycleScope.launch {
            val saved = try {
                BackupRestore.read(this@LoginActivity, uri)?.let(BackupRestore::savedLogin)
            } catch (_: Exception) {
                showError("Couldn't read that file. Choose an MKTV backup file (.json).")
                return@launch
            }
            if (saved == null) {
                showError("This backup has no saved login. Enter your login details instead.")
                return@launch
            }
            if (importing) { showError("Wait until the playlist has been added."); return@launch }
            fillForm(saved.serverUrl, saved.username, saved.password)
            viewModel.pendingBackup = BackupRestore.Pending(uri, saved.serverUrl, saved.username)
            showPanel(Panel.FORM, focus = false)
            showPasteResult("Signing in with the login saved in your backup. Your favorites and settings are restored once you're signed in.")
            attemptLogin()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val restoreUri = intent?.data
        if (restoreUri?.scheme == "mktv" && restoreUri.host == "restore") {
            // A login link opened from outside: fill the form, sign in only when Connect is pressed. Its away
            // address isn't used: the login would go to an address nobody sees in the form.
            showLoginScreen(savedInstanceState)
            if (savedInstanceState == null) {
                restoreUri.getQueryParameter("d")?.let { if (applyShareCode(it)) { sharedRoute = null; showPanel(Panel.FORM) } }
            }
            return
        }
        lifecycleScope.launch {
            val creds = prefs.credentials.first()
            // Mid-setup (rotated while loading channels, or on the Ready panel) the login is already
            // saved: stay and finish here instead of jumping to Home.
            if (LoginFlow.skipLogin(creds.isLoggedIn, viewModel.state.value)) {
                goToHome()
                return@launch
            }
            showLoginScreen(savedInstanceState)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (!shown) return
        outState.putString(KEY_PANEL, panel.name)
        outState.putStringArray(KEY_ROUTE, sharedRoute)
        outState.putBoolean(KEY_OPTIONS, binding.panelOptions.visibility == View.VISIBLE)
        outState.putBoolean(KEY_ADVANCED, binding.panelAdvanced.visibility == View.VISIBLE)
    }

    private fun showLoginScreen(saved: Bundle?) {
        binding = ActivityLoginBinding.inflate(layoutInflater)
        setContentView(binding.root)
        shown = true
        if (sharedRoute == null) sharedRoute = saved?.getStringArray(KEY_ROUTE)
        isTv = isLargeScreenDevice()
        setupTexts()
        setupListeners()
        setupFocusAndScroll()
        onBackPressedDispatcher.addCallback(this, backHandler)
        setOptionsOpen(saved?.getBoolean(KEY_OPTIONS) == true)
        setAdvancedOpen(saved?.getBoolean(KEY_ADVANCED) == true)
        val restored = saved?.getString(KEY_PANEL)?.let { runCatching { Panel.valueOf(it) }.getOrNull() }
        showPanel(restored ?: Panel.WELCOME, focus = true)
        observeState()
    }

    // ── Panels ──────────────────────────────────────────────────────────────────────────────

    private fun showPanel(next: Panel, focus: Boolean = true) {
        panel = next
        binding.panelWelcome.visibility = if (next == Panel.WELCOME) View.VISIBLE else View.GONE
        binding.panelForm.visibility = if (next == Panel.FORM) View.VISIBLE else View.GONE
        binding.panelProgress.visibility = if (next == Panel.PROGRESS) View.VISIBLE else View.GONE
        binding.tvSubtitle.text = when (next) {
            Panel.WELCOME -> getString(R.string.login_subtitle)
            Panel.FORM -> getString(R.string.login_form_title)
            Panel.PROGRESS -> getString(R.string.login_setting_up)
        }
        if (focus) focusPanel()
        binding.scrollLogin.post { binding.scrollLogin.smoothScrollTo(0, 0) }
    }

    /** Focus for remotes and keyboards. Never an input on the welcome panel (no keyboard pops up). */
    private fun focusPanel() {
        when (panel) {
            Panel.WELCOME -> firstVisible(binding.btnLoginFromPhone, binding.btnEnterDetails)?.requestFocus()
            Panel.FORM -> if (isTv) {
                val empty = listOf(binding.etServerUrl, binding.etUsername, binding.etPassword).firstOrNull { it.text.isNullOrBlank() }
                (empty ?: binding.btnLogin).requestFocus()
            }
            Panel.PROGRESS -> firstVisible(binding.btnWatchLive, binding.btnGoHome, binding.btnUseDifferent, binding.btnProgressCancel)?.requestFocus()
        }
    }

    private fun firstVisible(vararg views: View): View? = views.firstOrNull { it.visibility == View.VISIBLE }

    private val backHandler = object : OnBackPressedCallback(true) {
        override fun handleOnBackPressed() {
            when {
                panel == Panel.PROGRESS -> when (viewModel.state.value) {
                    is LoginFlow.State.Ready -> goToHome()
                    // Signing in: stops it. Loading channels after signing in: finishes by itself shortly.
                    is LoginFlow.State.Working -> if (viewModel.cancel()) showPanel(Panel.FORM)
                    else -> showPanel(Panel.FORM)
                }
                panel == Panel.FORM -> {
                    viewModel.reset()
                    // Backing out abandons a backup restore that hasn't happened yet.
                    viewModel.pendingBackup = null
                    binding.tvPasteResult.visibility = View.GONE
                    showPanel(Panel.WELCOME)
                    binding.btnEnterDetails.requestFocus()
                }
                binding.panelOptions.visibility == View.VISIBLE -> {
                    setOptionsOpen(false)
                    binding.btnOtherOptions.requestFocus()
                }
                else -> {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        }
    }

    // ── Setup of the screen ─────────────────────────────────────────────────────────────────

    private fun setupTexts() {
        val hasCamera = packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_CAMERA_ANY)
        if (isTv) {
            binding.btnLoginFromPhone.text = twoLine(getString(R.string.login_set_up_with_phone), getString(R.string.login_set_up_with_phone_desc))
            binding.btnEnterDetails.text = getString(R.string.login_enter_details)
        } else if (!hasCamera) {
            // A car box in the phone layout: it can't scan a code, so it shows one, like a TV.
            binding.btnLoginFromPhone.text = twoLine(getString(R.string.login_set_up_with_phone), getString(R.string.login_set_up_with_phone_desc_touch))
            binding.btnEnterDetails.text = getString(R.string.login_enter_or_paste)
        } else {
            // A phone sets itself up: typing / pasting is the main way. Setting up from another phone
            // stays under the other options, because some car boxes report a camera they don't have.
            binding.btnLoginFromPhone.visibility = View.GONE
            binding.btnPhoneSetupOption.visibility = View.VISIBLE
            binding.btnPhoneSetupOption.text = twoLine(getString(R.string.login_option_other_phone), getString(R.string.login_set_up_with_phone_desc_touch))
            binding.btnEnterDetails.text = getString(R.string.login_enter_or_paste)
            stylePrimary(binding.btnEnterDetails)
            (binding.btnEnterDetails.layoutParams as? android.view.ViewGroup.MarginLayoutParams)?.topMargin = dp(20)
        }
        // No camera (most TVs): nothing to scan with.
        binding.btnScanQr.visibility = if (hasCamera) View.VISIBLE else View.GONE
        if (hasCamera) binding.btnScanQr.text = twoLine(getString(R.string.login_scan_qr), getString(R.string.login_option_scan_desc))
        binding.btnConnectRoost.text = twoLine(getString(R.string.login_option_roost), getString(R.string.login_option_roost_desc))
        binding.btnImportM3u.text = twoLine(getString(R.string.login_option_m3u_url), getString(R.string.login_option_m3u_url_desc))
        binding.btnImportM3uFile.text = twoLine(getString(R.string.login_option_m3u_file), getString(R.string.login_option_m3u_file_desc))
        binding.btnRestoreFromBackup.text = twoLine(getString(R.string.login_option_backup), getString(R.string.login_option_backup_desc))
        binding.btnReceiveCast.text = twoLine(getString(R.string.login_option_cast), getString(R.string.login_option_cast_desc))
    }

    private fun stylePrimary(b: MaterialButton) {
        b.backgroundTintList = ContextCompat.getColorStateList(this, R.color.login_btn_primary_bg)
        b.strokeColor = ContextCompat.getColorStateList(this, R.color.login_btn_primary_stroke)
        b.setTextColor(ContextCompat.getColorStateList(this, R.color.login_btn_primary_text))
        b.setTypeface(b.typeface, Typeface.BOLD)
        b.textSize = 17f
    }

    private fun twoLine(title: String, description: String): CharSequence = SpannableStringBuilder().apply {
        append(title, StyleSpan(Typeface.BOLD), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        append("\n")
        append(description, RelativeSizeSpan(0.85f), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }

    private fun setupListeners() {
        binding.btnLoginFromPhone.setOnClickListener { showLoginFromPhoneDialog() }
        binding.btnPhoneSetupOption.setOnClickListener { showLoginFromPhoneDialog() }
        binding.btnEnterDetails.setOnClickListener { showPanel(Panel.FORM) }
        binding.btnScanQr.setOnClickListener { scanQrClicked() }
        binding.btnOtherOptions.setOnClickListener {
            val open = binding.panelOptions.visibility != View.VISIBLE
            setOptionsOpen(open)
            if (open) firstVisible(binding.btnPhoneSetupOption, binding.btnConnectRoost)?.requestFocus()
        }
        binding.btnConnectRoost.setOnClickListener { roostLauncher.launch(com.iptvapp.ui.roost.ConnectRoostActivity.intent(this, forLogin = true)) }
        binding.btnImportM3u.setOnClickListener { showM3uUrlDialog() }
        binding.btnImportM3uFile.setOnClickListener { com.iptvapp.util.FilePicker.open(this, m3uFileLauncher, arrayOf("*/*", "text/*", "audio/x-mpegurl"), "Use the playlist's web address instead.") }
        binding.btnRestoreFromBackup.setOnClickListener { com.iptvapp.util.FilePicker.open(this, restoreFromBackupLauncher, arrayOf("*/*")) }
        binding.btnReceiveCast.setOnClickListener { showReceiveCastDialog() }
        binding.btnHelp.setOnClickListener { showHelp() }
        // Favorites, look and layout from another MKTV; the TV provider login is still entered here.
        binding.btnCopySetup.setOnClickListener { startActivity(com.iptvapp.ui.setup.EasyTransferActivity.intent(this)) }

        binding.btnPasteDetails.setOnClickListener { pasteFromClipboard() }
        binding.btnAdvanced.setOnClickListener {
            val open = binding.panelAdvanced.visibility != View.VISIBLE
            setAdvancedOpen(open)
            if (open) binding.etNickname.requestFocus()
        }
        binding.etPassword.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) { attemptLogin(); true } else false
        }
        binding.etEpgUrl.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) { attemptLogin(); true } else false
        }
        binding.btnLogin.setOnClickListener { attemptLogin() }
        binding.btnFormBack.setOnClickListener { backHandler.handleOnBackPressed() }

        binding.btnWatchLive.setOnClickListener { goToHome(watchLive = true) }
        binding.btnGoHome.setOnClickListener { goToHome() }
        binding.btnStartTour.setOnClickListener { goToHome(tour = true) }
        // Easy Mode (EasyMode): an optional, reversible choice; Go to Home stays Full MKTV.
        binding.btnUseEasyMode.setOnClickListener {
            com.iptvapp.ui.easy.EasyHomeActivity.switchToEasy(this)
            finish()
        }
        binding.btnProgressCancel.setOnClickListener { if (viewModel.cancel()) showPanel(Panel.FORM) }
        binding.btnUseDifferent.setOnClickListener {
            lifecycleScope.launch {
                // Signed in, but nothing to watch: forget this login and go back to the form.
                try { repository.logout() } catch (_: Exception) {}
                viewModel.reset()
                showPanel(Panel.FORM)
            }
        }

        // Editing a field clears its error line.
        clearErrorOnEdit(binding.etServerUrl, binding.tilServerUrl)
        clearErrorOnEdit(binding.etUsername, binding.tilUsername)
        clearErrorOnEdit(binding.etPassword, binding.tilPassword)
        // A whole "…/get.php?username=…&password=…" link pasted into the address box: split it up.
        binding.etServerUrl.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                val text = s?.toString() ?: return
                if (!text.contains("username=", ignoreCase = true)) return
                val login = CredentialParser.loginLink(text.trim()) ?: return
                binding.etServerUrl.post {
                    fillForm(login.first, login.second, login.third)
                    showPasteResult("That link had your username and password in it, so they've been filled in. Check them, then tap Connect.")
                }
            }
        })
    }

    private fun clearErrorOnEdit(et: EditText, til: TextInputLayout) {
        et.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (til.error != null) { til.error = null; til.isErrorEnabled = false }
            }
        })
    }

    private fun setOptionsOpen(open: Boolean) {
        binding.panelOptions.visibility = if (open) View.VISIBLE else View.GONE
        binding.btnOtherOptions.text = getString(if (open) R.string.login_other_options_open else R.string.login_other_options)
        binding.btnOtherOptions.contentDescription = binding.btnOtherOptions.text.toString() + if (open) ", expanded" else ", collapsed"
    }

    private fun setAdvancedOpen(open: Boolean) {
        binding.panelAdvanced.visibility = if (open) View.VISIBLE else View.GONE
        binding.btnAdvanced.text = getString(if (open) R.string.login_fewer_options else R.string.login_more_options)
        binding.btnAdvanced.contentDescription = binding.btnAdvanced.text.toString() + if (open) ", expanded" else ", collapsed"
        // The keyboard's Next/Done follow what's showing.
        binding.etPassword.imeOptions = (if (open) EditorInfo.IME_ACTION_NEXT else EditorInfo.IME_ACTION_DONE) or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        binding.etPassword.nextFocusDownId = if (open) R.id.etNickname else View.NO_ID
    }

    private fun setupFocusAndScroll() {
        val inputBoxes = listOf(
            binding.etServerUrl to binding.tilServerUrl,
            binding.etUsername to binding.tilUsername,
            binding.etPassword to binding.tilPassword,
            binding.etNickname to binding.tilNickname,
            binding.etEpgUrl to binding.tilEpgUrl,
        )
        val boxBg = ContextCompat.getColorStateList(this, R.color.login_input_box_bg)
        val focusedBg = boxBg?.getColorForState(intArrayOf(android.R.attr.state_focused, android.R.attr.state_enabled), 0)
        val defaultBg = boxBg?.defaultColor
        if (boxBg != null) inputBoxes.forEach { (_, til) -> til.setBoxBackgroundColorStateList(boxBg) }
        val pad = dp(28)
        fun keepVisible(view: View) = view.post {
            view.requestRectangleOnScreen(android.graphics.Rect(0, -pad, view.width, view.height + pad), false)
        }
        for ((et, til) in inputBoxes) {
            et.setOnFocusChangeListener { view, hasFocus ->
                if (focusedBg != null && defaultBg != null) til.setBoxBackgroundColor(if (hasFocus) focusedBg else defaultBg)
                if (hasFocus) keepVisible(view)
            }
        }
        val buttons = listOf(
            binding.btnLoginFromPhone, binding.btnEnterDetails, binding.btnScanQr, binding.btnOtherOptions,
            binding.btnPhoneSetupOption, binding.btnConnectRoost, binding.btnImportM3u, binding.btnImportM3uFile, binding.btnRestoreFromBackup, binding.btnReceiveCast,
            binding.btnHelp, binding.btnCopySetup, binding.btnPasteDetails, binding.btnAdvanced, binding.btnLogin, binding.btnFormBack,
            binding.btnWatchLive, binding.btnGoHome, binding.btnStartTour, binding.btnUseEasyMode, binding.btnUseDifferent, binding.btnProgressCancel,
        )
        for (b in buttons) b.setOnFocusChangeListener { v, hasFocus -> if (hasFocus) keepVisible(v) }
    }

    // ── Signing in ──────────────────────────────────────────────────────────────────────────

    /** Starts signing in with the form's values; false when it didn't start (already running, or form problems). */
    private fun attemptLogin(): Boolean {
        // One way in at a time: a playlist being added finishes this screen when it's done.
        if (importing) {
            showError("Wait until the playlist has been added.")
            return false
        }
        clearFieldErrors()
        binding.tvFormError.visibility = View.GONE
        val route = routeForForm()
        if (route != null && binding.etNickname.text.isNullOrBlank()) binding.etNickname.setText("Roost")
        val started = viewModel.login(
            server = binding.etServerUrl.text.toString(),
            username = binding.etUsername.text.toString(),
            password = binding.etPassword.text.toString(),
            nickname = binding.etNickname.text.toString(),
            epgUrl = binding.etEpgUrl.text.toString(),
            route = route,
        )
        // The same mistakes twice give an equal Failed state, which the state flow doesn't send
        // again, so the messages cleared above would stay cleared. Show them from here.
        if (!started) (viewModel.state.value as? LoginFlow.State.Failed)?.let { showFailure(it) }
        return started
    }

    private fun observeState() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.state.collect { render(it) }
            }
        }
    }

    private fun render(state: LoginFlow.State) {
        renderStages(state)
        when (state) {
            is LoginFlow.State.Idle -> {
                clearFieldErrors()
                binding.tvFormError.visibility = View.GONE
                if (panel == Panel.PROGRESS) showPanel(Panel.FORM)
            }
            is LoginFlow.State.Working -> {
                if (panel != Panel.PROGRESS) showPanel(Panel.PROGRESS, focus = false)
                binding.tvProgressTitle.text = getString(R.string.login_setting_up)
                binding.progressBar.visibility = View.VISIBLE
                binding.tvProgressNote.visibility = View.GONE
                listOf(binding.btnWatchLive, binding.btnGoHome, binding.btnStartTour, binding.btnUseEasyMode, binding.btnUseDifferent).forEach { it.visibility = View.GONE }
                // Cancelling is only offered until the provider answers (see LoginFlow.cancel).
                val cancellable = state.stage == LoginFlow.Stage.CONNECTING
                binding.btnProgressCancel.visibility = if (cancellable) View.VISIBLE else View.GONE
                if (cancellable && !binding.btnProgressCancel.hasFocus()) binding.btnProgressCancel.requestFocus()
                setPhoneStatus(if (state.stage == LoginFlow.Stage.LOADING_CHANNELS) "✓ Signed in. Loading channels…" else "Signing in…")
                if (state.stage == LoginFlow.Stage.LOADING_CHANNELS) phoneServer?.markDone("Signed in. Your TV is loading your channels — you can close this page.")
            }
            is LoginFlow.State.Failed -> {
                if (panel != Panel.FORM) showPanel(Panel.FORM, focus = false)
                showFailure(state)
            }
            is LoginFlow.State.Ready -> {
                if (panel != Panel.PROGRESS) showPanel(Panel.PROGRESS, focus = false)
                showReady(state)
            }
        }
    }

    private fun showFailure(state: LoginFlow.State.Failed) {
        clearFieldErrors()
        val fieldViews = mapOf(
            LoginFlow.Field.SERVER to binding.tilServerUrl,
            LoginFlow.Field.USERNAME to binding.tilUsername,
            LoginFlow.Field.PASSWORD to binding.tilPassword,
        )
        for ((field, message) in state.fieldErrors) fieldViews[field]?.error = message
        val text = LoginFlow.describe(state)
        if (text != null) {
            binding.tvFormError.text = text
            binding.tvFormError.visibility = View.VISIBLE
        } else {
            binding.tvFormError.visibility = View.GONE
        }
        // Remote / keyboard: to the first thing to fix (inputs first, then the message's Connect).
        val firstBad = listOf(LoginFlow.Field.SERVER, LoginFlow.Field.USERNAME, LoginFlow.Field.PASSWORD)
            .firstOrNull { it in state.fieldErrors }
        when (firstBad) {
            LoginFlow.Field.SERVER -> binding.etServerUrl.requestFocus()
            LoginFlow.Field.USERNAME -> binding.etUsername.requestFocus()
            LoginFlow.Field.PASSWORD -> binding.etPassword.requestFocus()
            null -> if (isTv) binding.btnLogin.requestFocus()
        }
        if (text != null) binding.tvFormError.post { binding.tvFormError.requestRectangleOnScreen(android.graphics.Rect(0, 0, binding.tvFormError.width, binding.tvFormError.height), false) }
        val forPhone = text ?: state.fieldErrors.values.joinToString(" ")
        phoneServer?.markFailed("$forPhone Fix it here and tap Send to TV again.")
        setPhoneStatus("⚠ ${forPhone.ifBlank { "Couldn't sign in." }} Fix it on your phone and send again.")
    }

    private fun showReady(state: LoginFlow.State.Ready) {
        // The tour is a choice on this panel now, not a surprise on Home.
        FeatureTourDialog.markSeen(this)
        binding.progressBar.visibility = View.GONE
        binding.btnProgressCancel.visibility = View.GONE
        val hasChannels = state.liveChannels > 0
        binding.tvProgressTitle.text = getString(if (hasChannels) R.string.login_ready_title else R.string.login_setting_up)
        binding.tvProgressNote.text = when {
            state.catalogProblem != null ->
                "You're signed in, but your channels didn't finish loading (${state.catalogProblem.title.lowercase()}). MKTV will try again on the Home screen."
            !hasChannels ->
                com.iptvapp.util.LoginProblem.EMPTY_CATALOG.message + " You can look around, or sign in with different details."
            else ->
                "${state.liveChannels} live channels are ready. The TV guide, movies and series keep loading in the background."
        }
        binding.tvProgressNote.visibility = View.VISIBLE
        binding.btnWatchLive.visibility = if (hasChannels) View.VISIBLE else View.GONE
        binding.btnGoHome.visibility = View.VISIBLE
        // The tour shows Full MKTV's screens: not offered while Easy Mode is on.
        binding.btnStartTour.visibility = if (com.iptvapp.data.easy.EasyMode.isOn(this)) View.GONE else View.VISIBLE
        // Already in Easy Mode (signing in again): its home opens anyway, so nothing to offer.
        binding.btnUseEasyMode.visibility = if (com.iptvapp.data.easy.EasyMode.isOn(this)) View.GONE else View.VISIBLE
        binding.btnUseDifferent.visibility = if (!hasChannels && state.catalogProblem == null) View.VISIBLE else View.GONE
        if (hasChannels) stylePrimary(binding.btnWatchLive) else stylePrimary(binding.btnGoHome)
        focusPanel()
        // The phone's session is used up; close its dialog once the phone has had a moment to see it.
        phoneServer?.markDone("Signed in. Your TV is ready — you can close this page.")
        setPhoneStatus("✓ Signed in")
        phoneDialog?.let { d -> binding.root.postDelayed({ d.dismiss() }, 1500) }
    }

    private fun renderStages(state: LoginFlow.State) {
        val rows = listOf(binding.tvStageConnect, binding.tvStageVerify, binding.tvStageChannels, binding.tvStageGuide, binding.tvStageReady)
        val labels = listOf(
            R.string.login_stage_connect, R.string.login_stage_verify, R.string.login_stage_channels,
            R.string.login_stage_guide, R.string.login_stage_ready,
        ).map(::getString)
        val marks = LoginFlow.marks(state)
        val noChannels = state is LoginFlow.State.Ready && state.catalogProblem == null && state.liveChannels == 0
        for (i in rows.indices) {
            val (icon, color, spoken) = when (marks[i]) {
                LoginFlow.Mark.PENDING -> Triple("○", R.color.login_stage_pending, "not started")
                LoginFlow.Mark.ACTIVE -> Triple("◉", R.color.login_ink, "in progress")
                LoginFlow.Mark.DONE -> Triple("✓", R.color.login_stage_done, "done")
                LoginFlow.Mark.BACKGROUND -> Triple("◐", R.color.login_stage_background, getString(R.string.login_stage_background))
                LoginFlow.Mark.FAILED -> Triple("!", R.color.login_error_text, if (noChannels) "no live channels found" else "didn't finish")
            }
            val label = when (marks[i]) {
                LoginFlow.Mark.ACTIVE -> labels[i] + "…"
                LoginFlow.Mark.BACKGROUND -> labels[i] + " — " + getString(R.string.login_stage_background)
                LoginFlow.Mark.FAILED -> labels[i] + " — " + spoken
                else -> labels[i]
            }
            rows[i].text = "$icon  $label"
            rows[i].setTextColor(ContextCompat.getColor(this, color))
            rows[i].setTypeface(null, if (marks[i] == LoginFlow.Mark.ACTIVE) Typeface.BOLD else Typeface.NORMAL)
            rows[i].contentDescription = "${labels[i]}, $spoken"
        }
    }

    private fun clearFieldErrors() {
        listOf(binding.tilServerUrl, binding.tilUsername, binding.tilPassword).forEach { it.error = null; it.isErrorEnabled = false }
    }

    private fun fillForm(server: String, username: String, password: String) {
        binding.etServerUrl.setText(server)
        binding.etUsername.setText(username)
        binding.etPassword.setText(password)
    }

    // ── Smart Paste ─────────────────────────────────────────────────────────────────────────

    /** Reads the clipboard — only now, because Paste was pressed — and fills what it finds. */
    private fun pasteFromClipboard() {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        val text = try {
            cm?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString()
        } catch (_: Exception) { null }
        if (text.isNullOrBlank()) {
            showPasteResult("There's nothing to paste. Copy your provider's message first (press and hold on it, then Copy), then tap Paste.")
            return
        }
        val found = CredentialParser.parse(text, ::decodeShare)
        when (found.kind) {
            CredentialParser.Kind.LOGIN, CredentialParser.Kind.SHARE_CODE -> {
                // A paste replaces all three: a field it left out (or gave two values for) is emptied,
                // never left holding an earlier login.
                fillForm(found.server.orEmpty(), found.username.orEmpty(), found.password.orEmpty())
                clearFieldErrors()
                val notFound = "Not found in what you pasted"
                for (f in found.missing) when (f) {
                    CredentialParser.Field.SERVER -> binding.tilServerUrl.error = notFound
                    CredentialParser.Field.USERNAME -> binding.tilUsername.error = notFound
                    CredentialParser.Field.PASSWORD -> binding.tilPassword.error = notFound
                }
                showPasteResult(CredentialParser.describe(found, "tap Connect") +
                    sharedRoute?.takeIf { found.kind == CredentialParser.Kind.SHARE_CODE }?.let { " Away from home MKTV will use ${it[1]}." }.orEmpty())
                (if (found.missing.isEmpty()) binding.btnLogin else when (found.missing.first()) {
                    CredentialParser.Field.SERVER -> binding.etServerUrl
                    CredentialParser.Field.USERNAME -> binding.etUsername
                    CredentialParser.Field.PASSWORD -> binding.etPassword
                }).requestFocus()
            }
            CredentialParser.Kind.M3U -> {
                showPasteResult(CredentialParser.describe(found, "tap Connect"))
                val url = found.m3uUrl ?: return
                MaterialAlertDialogBuilder(this)
                    .setTitle("Add this playlist?")
                    .setMessage("What you pasted is a playlist link, not a username and password. MKTV can add it as your channel list.")
                    .setPositiveButton("Add playlist") { _, _ -> lifecycleScope.launch { runImport { repository.importM3uFromUrl(url) } } }
                    .setNegativeButton(R.string.login_cancel, null)
                    .show()
            }
            else -> showPasteResult(CredentialParser.describe(found, "tap Connect"))
        }
    }

    private fun showPasteResult(message: String) {
        binding.tvPasteResult.text = message
        binding.tvPasteResult.visibility = View.VISIBLE
    }

    private fun decodeShare(raw: String): CredentialParser.ShareLogin? =
        LoginShareCode.decode(raw)?.let { noteRoute(it); CredentialParser.ShareLogin(it.serverUrl, it.username, it.password) }

    /** A scanned or pasted code's second address (Roost away from home): home, away, and "1" when that one lists everything. */
    @Volatile private var sharedRoute: Array<String>? = null

    private fun noteRoute(login: LoginShareCode.Login) {
        sharedRoute = if (login.away.isEmpty()) null else arrayOf(login.serverUrl, login.away, if (login.awayFull) "1" else "")
    }

    /** What to sign in with besides the form; not when another server was typed since. */
    private fun routeForForm(): com.iptvapp.data.roost.ServerRoutes.Route? {
        val (home, away, full) = sharedRoute ?: return null
        if (!com.iptvapp.data.roost.ServerRoutes.sameServer(home, com.iptvapp.util.ServerAddress.clean(binding.etServerUrl.text.toString()))) return null
        return com.iptvapp.data.roost.ServerRoutes.Route(home, away, full == "1")
    }

    /** Fills the form from an MKTV login code or link; false when it isn't one. */
    private fun applyShareCode(raw: String): Boolean {
        val login = LoginShareCode.decode(raw) ?: return false
        noteRoute(login)
        fillForm(login.serverUrl, login.username, login.password)
        return true
    }

    // ── Other ways in ───────────────────────────────────────────────────────────────────────

    private fun scanQrClicked() {
        val granted = ContextCompat.checkSelfPermission(this, android.Manifest.permission.CAMERA) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
        if (granted) launchQrScanner() else cameraPermissionLauncher.launch(android.Manifest.permission.CAMERA)
    }

    private fun launchQrScanner() {
        qrScanLauncher.launch(ScanOptions().apply {
            setDesiredBarcodeFormats(ScanOptions.QR_CODE)
            setPrompt("Scan the login code shown on your other MKTV device")
            setBeepEnabled(false)
            setOrientationLocked(true)
        })
    }

    /**
     * A QR code the phone scans to open a page on this device's Wi-Fi address, where the login the
     * provider sent is typed or pasted and sent here; then this signs in. The dialog stays up while
     * signing in and says how it went, so a mistake can be fixed on the phone and sent again.
     * Closing it ends the session: nothing sent after that is used.
     */
    private fun showLoginFromPhoneDialog() {
        if (importing || viewModel.isBusy || phoneDialog != null) return
        val server = PhoneLoginServer(decodeShare = ::decodeShare, isTv = isTv)
        val status = TextView(this).apply {
            textSize = 16f
            setPadding(0, dp(14), 0, 0)
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            text = "Waiting for your phone…"
        }
        val url = server.start(
            this,
            onExpired = {
                runOnUiThread {
                    if (phoneServer === server) status.text = "This code has expired. Close it and choose Set up with your phone again."
                }
            },
        ) { login ->
            runOnUiThread {
                // Closed while it was on its way: don't sign in behind the viewer's back.
                if (isFinishing || isDestroyed || !server.isRunning || phoneServer !== server) return@runOnUiThread
                fillForm(login.serverUrl, login.username, login.password)
                if (!attemptLogin()) {
                    val reason = if (importing) "${if (isTv) "This TV" else "MKTV"} is busy adding a playlist. Wait a moment, then send again." else if (viewModel.isBusy) "${if (isTv) "This TV" else "MKTV"} is already signing in. Wait a moment." else "Check the details and send again."
                    server.markFailed(reason)
                    status.text = "⚠ $reason"
                }
            }
        }
        if (url == null) {
            Snackbar.make(binding.root, "Connect this device to Wi-Fi or Ethernet, then try again", Snackbar.LENGTH_LONG).show()
            return
        }
        phoneServer = server
        phoneStatus = status
        phoneDialog = com.iptvapp.ui.QrCodeDialog.show(
            this,
            title = getString(R.string.login_set_up_with_phone),
            qrText = url,
            description = "QR code to set up MKTV from your phone",
            steps = listOf(
                "Open your phone's camera and point it at this code",
                "Tap the link that appears",
                "Paste your provider's message, or type the server, username and password",
                if (isTv) "Tap Send to TV" else "Tap Send login",
            ),
            note = "Already use MKTV on your phone? There, open Settings, Share login and tap Copy login, then paste it on the page. " +
                (if (isTv) "Your phone must be on the same Wi-Fi as this device. " else "Your phone must be on the same Wi-Fi as this device, or be the hotspot it uses. ") +
                "The code works for 15 minutes, only while it's on screen, and your login isn't stored anywhere else.",
            onClose = {
                server.stop()
                if (phoneServer === server) {
                    phoneServer = null
                    phoneDialog = null
                    phoneStatus = null
                }
                // Back where it was opened from (dialogs can drop focus on TVs).
                if (!isFinishing && panel == Panel.WELCOME) firstVisible(binding.btnLoginFromPhone, binding.btnPhoneSetupOption)?.requestFocus()
            },
            extra = status,
        )
    }

    private fun setPhoneStatus(text: String) {
        phoneStatus?.text = text
    }

    private fun showM3uUrlDialog() {
        val input = EditText(this).apply {
            hint = "http://example.com/playlist.m3u"
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI
            contentDescription = "Playlist link"
            setPadding(dp(20), dp(12), dp(20), dp(12))
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.login_option_m3u_url)
            .setMessage("Paste the playlist link your provider sent. It usually ends in .m3u or has \"m3u\" in it.")
            .setView(input)
            .setPositiveButton("Add playlist") { _, _ ->
                val url = com.iptvapp.util.ServerAddress.clean(input.text.toString())
                if (url.isEmpty()) return@setPositiveButton
                val login = CredentialParser.loginLink(url)
                if (login != null) {
                    // A provider login hidden in a playlist link: signing in gets the guide, movies
                    // and series as well. Offer it, don't force it.
                    MaterialAlertDialogBuilder(this)
                        .setTitle("This link has a login in it")
                        .setMessage("It holds your server, username and password. Signing in with them also gets you the TV guide, movies and series. You can still add it as a plain playlist.")
                        .setPositiveButton("Sign in with it") { _, _ ->
                            fillForm(login.first, login.second, login.third)
                            showPanel(Panel.FORM)
                            showPasteResult("Filled in from your playlist link. Check the details, then tap Connect.")
                        }
                        .setNegativeButton("Add as playlist") { _, _ -> lifecycleScope.launch { runImport { repository.importM3uFromUrl(url) } } }
                        .show()
                } else {
                    lifecycleScope.launch { runImport { repository.importM3uFromUrl(url) } }
                }
            }
            .setNegativeButton(R.string.login_cancel, null)
            .show()
    }

    private suspend fun runImport(import: suspend () -> Resource<Int>) {
        if (importing) return
        if (viewModel.isBusy) { showError("Wait until signing in has finished."); return }
        importing = true
        val working = Snackbar.make(binding.root, "Adding your playlist…", Snackbar.LENGTH_INDEFINITE).also { it.show() }
        val result = try { import() } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { Resource.Error("failed", e) }
        working.dismiss()
        importing = false
        when (result) {
            is Resource.Success -> {
                if (result.data <= 0) {
                    showError("That playlist has no channels in it. Check the link or file.")
                } else {
                    Snackbar.make(binding.root, "Added ${result.data} channels", Snackbar.LENGTH_SHORT).show()
                    goToHome()
                }
            }
            is Resource.Error -> {
                val problem = com.iptvapp.util.LoginProblem.classify(result.cause, LoginViewModel.isOnline(this))
                showError(
                    if (problem == com.iptvapp.util.LoginProblem.UNKNOWN || problem == com.iptvapp.util.LoginProblem.INVALID_ADDRESS)
                        "Couldn't read that playlist. Check the link or file and try again."
                    else "Couldn't add the playlist. ${problem.message}"
                )
            }
            else -> {}
        }
    }

    private fun showHelp() {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.login_help_title)
            .setMessage(R.string.login_help_body)
            .setPositiveButton("OK", null)
            .setOnDismissListener { if (!isFinishing) binding.btnHelp.requestFocus() }
            .show()
    }

    // No account needed on this device at all — see CastRelayManager kdoc. Creates a fresh
    // session, shows its code as a QR, and waits for a sender elsewhere to scan it and push a
    // stream. castConsumed distinguishes "dialog dismissed because playback started" (session
    // already ending on its own terms) from "dialog dismissed by the user backing out" (session
    // never got used, clean it up) so the abandon-cleanup below doesn't double-delete.
    private fun showReceiveCastDialog() {
        castConsumed = false
        lifecycleScope.launch {
            val code = try {
                castRelay.createSession()
            } catch (_: Exception) {
                Snackbar.make(binding.root, "Couldn't start receiving. Check the internet connection and try again.", Snackbar.LENGTH_LONG).show()
                return@launch
            }
            castSessionCode = code

            val size = 480
            val matrix = com.google.zxing.qrcode.QRCodeWriter().encode(code, com.google.zxing.BarcodeFormat.QR_CODE, size, size)
            val bitmap = android.graphics.Bitmap.createBitmap(size, size, android.graphics.Bitmap.Config.ARGB_8888)
            for (x in 0 until size) for (y in 0 until size) {
                bitmap.setPixel(x, y, if (matrix[x, y]) Color.BLACK else Color.WHITE)
            }

            val statusText = TextView(this@LoginActivity).apply {
                text = "Waiting for a channel to be cast here…"
                setPadding(0, 24, 0, 0)
                gravity = android.view.Gravity.CENTER
            }
            val container = android.widget.LinearLayout(this@LoginActivity).apply {
                orientation = android.widget.LinearLayout.VERTICAL
                setPadding(32, 32, 32, 32)
                addView(android.widget.ImageView(this@LoginActivity).apply {
                    setImageBitmap(bitmap)
                    contentDescription = "QR code for another device to cast to this one"
                })
                addView(statusText)
            }

            val dialog = MaterialAlertDialogBuilder(this@LoginActivity)
                .setTitle("Receive a cast")
                .setView(container)
                .setNegativeButton(R.string.login_cancel, null)
                .setOnDismissListener {
                    castListenerRegistration?.remove()
                    castListenerRegistration = null
                    if (!castConsumed) {
                        val abandonedCode = castSessionCode
                        castSessionCode = null
                        if (abandonedCode != null) lifecycleScope.launch { castRelay.endSession(abandonedCode) }
                    }
                    if (!isFinishing && panel == Panel.WELCOME) binding.btnReceiveCast.requestFocus()
                }
                .show()

            castListenerRegistration = castRelay.listen(code) { payload ->
                castConsumed = true
                startActivity(Intent(this@LoginActivity, com.iptvapp.ui.player.PlayerActivity::class.java).apply {
                    putExtra("stream_url", payload.url)
                    putExtra("stream_title", payload.title)
                    // Session stays open — PlayerActivity attaches its own listener (see
                    // attachCastSessionListener) so casting a different channel later doesn't
                    // require a brand new QR code, and owns ending the session on its own exit.
                    putExtra("cast_session_code", code)
                    // Carry the channel pack so the receiver can change channel on its own.
                    putExtra("cast_channels", com.iptvapp.sync.CastRelayManager.encodePack(payload.channels))
                })
                dialog.dismiss()
            }
        }
    }

    private fun showError(message: String) {
        if (!shown) return
        Snackbar.make(binding.root, message, Snackbar.LENGTH_LONG).show()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    // Same choice as SplashActivity: TV home on large screens, phone home otherwise.
    // [watchLive] opens the channel guide (nothing plays until a channel is picked); [tour] starts the tour.
    private fun goToHome(watchLive: Boolean = false, tour: Boolean = false) {
        // Easy Mode stays on through signing in again: its home, opening Live TV if that was picked.
        if (com.iptvapp.data.easy.EasyMode.isOn(this)) {
            com.iptvapp.ui.easy.EasyHomeActivity.switchToEasy(this, if (watchLive) com.iptvapp.data.easy.EasyMode.Tile.LIVE else null)
            finish()
            return
        }
        val homeClass = if (isLargeScreenDevice()) TvHomeActivity::class.java else HomeActivity::class.java
        startActivity(Intent(this, homeClass).apply {
            if (watchLive) putExtra(TvHomeActivity.EXTRA_REMOTE_GUIDE, true)
            if (tour) putExtra(FeatureTourDialog.EXTRA_START_TOUR, true)
        })
        finish()
    }

    companion object {
        private const val KEY_PANEL = "login_panel"
        private const val KEY_ROUTE = "login_shared_route"
        private const val KEY_OPTIONS = "login_options_open"
        private const val KEY_ADVANCED = "login_advanced_open"
    }
}
