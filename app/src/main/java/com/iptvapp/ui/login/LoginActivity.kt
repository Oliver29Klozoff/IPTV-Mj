package com.iptvapp.ui.login

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.DocumentsContract
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.iptvapp.R
import com.iptvapp.data.local.IptvDatabase
import com.iptvapp.data.local.PreferencesManager
import com.iptvapp.data.repository.XtreamRepository
import com.iptvapp.databinding.ActivityLoginBinding
import com.iptvapp.ui.home.HomeActivity
import com.iptvapp.ui.home.TvHomeActivity
import com.iptvapp.util.Resource
import com.iptvapp.util.isLargeScreenDevice
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import javax.inject.Inject

@AndroidEntryPoint
class LoginActivity : com.iptvapp.ui.MktvActivity() {
    private lateinit var binding: ActivityLoginBinding
    private val viewModel: LoginViewModel by viewModels()

    @Inject lateinit var prefs: PreferencesManager
    @Inject lateinit var db: IptvDatabase
    @Inject lateinit var repository: XtreamRepository
    @Inject lateinit var castRelay: com.iptvapp.sync.CastRelayManager

    private var castListenerRegistration: com.google.firebase.firestore.ListenerRegistration? = null
    private var castSessionCode: String? = null
    private var castConsumed = false

    private val m3uFileLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            lifecycleScope.launch {
                try {
                    val text = contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() } ?: return@launch
                    setLoading(true)
                    val result = repository.importM3uFromText(text)
                    setLoading(false)
                    when (result) {
                        is Resource.Success -> {
                            Snackbar.make(binding.root, "Imported ${result.data} channels", Snackbar.LENGTH_SHORT).show()
                            goToHome()
                        }
                        is Resource.Error -> showError("Import failed: ${result.message}")
                        else -> {}
                    }
                } catch (e: Exception) {
                    setLoading(false)
                    showError("Import failed: ${e.message}")
                }
            }
        }
    }

    private val qrScanLauncher = registerForActivityResult(ScanContract()) { result ->
        val text = result.contents ?: return@registerForActivityResult
        if (!applyRestorePayload(text)) {
            Snackbar.make(binding.root, "That isn't an MKTV login code. On the other device: Settings → Share login.", Snackbar.LENGTH_LONG).show()
        } else {
            // Scanned on purpose here, so sign straight in. (A link opened from outside the app only
            // fills the form: nothing should switch someone's login without them pressing Connect.)
            attemptLogin()
        }
    }

    private val cameraPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) launchQrScanner() else {
            Snackbar.make(binding.root, "Camera permission is required to scan", Snackbar.LENGTH_LONG).show()
        }
    }

    private val restoreLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val uri = result.data?.data
        if (uri != null) {
            lifecycleScope.launch {
                try {
                    restoreBackup(uri)
                } catch (e: Exception) {
                    android.util.Log.e("RESTORE", "Restore failed", e)
                }
                goToHome()
            }
        } else {
            goToHome()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Handle mktv://restore?d= QR scan from TV
        val restoreUri = intent?.data
        if (restoreUri?.scheme == "mktv" && restoreUri.host == "restore") {
            handleRestoreDeepLink(restoreUri)
            return
        }
        lifecycleScope.launch {
            val creds = prefs.credentials.first()
            if (creds.isLoggedIn) {
                goToHome()
                return@launch
            }
            showLoginForm()
        }
    }

    private fun handleRestoreDeepLink(uri: Uri) {
        showLoginForm()
        val encoded = uri.getQueryParameter("d") ?: return
        applyRestorePayload(encoded)
    }

    /** Parses a raw `mktv://restore?d=` value OR a bare base64 payload (from an in-app QR scan)
     * and fills the login form. Returns false if the text isn't a recognized MKTV backup payload. */
    private fun applyRestorePayload(raw: String): Boolean {
        val login = com.iptvapp.util.LoginShareCode.decode(raw) ?: return false
        binding.etServerUrl.setText(login.serverUrl)
        binding.etUsername.setText(login.username)
        binding.etPassword.setText(login.password)
        return true
    }

    private fun scanQrClicked() {
        val granted = ContextCompat.checkSelfPermission(this, android.Manifest.permission.CAMERA) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
        if (granted) launchQrScanner() else cameraPermissionLauncher.launch(android.Manifest.permission.CAMERA)
    }

    private fun launchQrScanner() {
        qrScanLauncher.launch(ScanOptions().apply {
            setDesiredBarcodeFormats(ScanOptions.QR_CODE)
            setPrompt("Scan the QR code shown on your TV")
            setBeepEnabled(false)
            setOrientationLocked(true)
        })
    }

    private fun showLoginForm() {
        binding = ActivityLoginBinding.inflate(layoutInflater)
        setContentView(binding.root)
        setupUI()
        setupTvFocusAndScroll()
        observeLoginState()
    }

    private fun setupTvFocusAndScroll() {
        val inputBoxes = listOf(
            binding.etServerUrl to binding.tilServerUrl,
            binding.etNickname to binding.tilNickname,
            binding.etUsername to binding.tilUsername,
            binding.etPassword to binding.tilPassword,
            binding.etEpgUrl to binding.tilEpgUrl
        )
        val boxBgColorStateList = ContextCompat.getColorStateList(this, R.color.login_input_box_bg)
        if (boxBgColorStateList != null) {
            inputBoxes.forEach { (_, til) ->
                til.setBoxBackgroundColorStateList(boxBgColorStateList)
            }
        }

        val pad = (28 * resources.displayMetrics.density).toInt()
        val focusedBg = boxBgColorStateList?.getColorForState(
            intArrayOf(android.R.attr.state_focused, android.R.attr.state_enabled),
            0
        )
        val defaultBg = boxBgColorStateList?.defaultColor

        for ((et, til) in inputBoxes) {
            et.setOnFocusChangeListener { view, hasFocus ->
                if (focusedBg != null && defaultBg != null) {
                    til.setBoxBackgroundColor(if (hasFocus) focusedBg else defaultBg)
                }
                if (hasFocus) {
                    view.post {
                        val rect = android.graphics.Rect(0, -pad, view.width, view.height + pad)
                        view.requestRectangleOnScreen(rect, false)
                    }
                }
            }
        }

        val buttonViews = listOf(
            binding.btnLogin,
            binding.btnLoginFromPhone,
            binding.btnImportM3u,
            binding.btnScanQr,
            binding.btnRestoreFromBackup,
            binding.btnReceiveCast
        )
        for (v in buttonViews) {
            v.setOnFocusChangeListener { view, hasFocus ->
                if (hasFocus) {
                    view.post {
                        val rect = android.graphics.Rect(0, -pad, view.width, view.height + pad)
                        view.requestRectangleOnScreen(rect, false)
                    }
                }
            }
        }

        if (isLargeScreenDevice()) {
            binding.etServerUrl.requestFocus()
        }
    }

    private fun setupUI() {
        binding.etPassword.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) { attemptLogin(); true } else false
        }
        binding.btnLogin.setOnClickListener { attemptLogin() }
        binding.btnImportM3u.setOnClickListener { showM3uImportDialog() }
        binding.btnLoginFromPhone.setOnClickListener { showLoginFromPhoneDialog() }
        binding.btnScanQr.setOnClickListener { scanQrClicked() }
        // No camera (TVs): nothing to scan with. The code is shown by Settings → Share login.
        val hasCamera = packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_CAMERA_ANY)
        binding.btnScanQr.visibility = if (hasCamera) View.VISIBLE else View.GONE
        binding.btnRestoreFromBackup.setOnClickListener { restoreFromBackupLauncher.launch(arrayOf("*/*")) }
        binding.btnReceiveCast.setOnClickListener { showReceiveCastDialog() }
    }

    /**
     * A QR code the phone scans to open a page on this device's Wi-Fi address, where the login the
     * provider sent is filled in and sent here; then this signs in. Nothing is typed on the remote.
     */
    private fun showLoginFromPhoneDialog() {
        val server = com.iptvapp.util.PhoneLoginServer()
        var dialog: androidx.appcompat.app.AlertDialog? = null
        val url = server.start(this) { login ->
            runOnUiThread {
                // Closed while the login was on its way: don't sign in behind the viewer's back.
                if (isFinishing || isDestroyed || !server.isRunning) return@runOnUiThread
                binding.etServerUrl.setText(login.serverUrl)
                binding.etUsername.setText(login.username)
                binding.etPassword.setText(login.password)
                dialog?.dismiss()
                attemptLogin()
            }
        }
        if (url == null) {
            Snackbar.make(binding.root, "Connect this device to Wi-Fi or Ethernet, then try again", Snackbar.LENGTH_LONG).show()
            return
        }
        dialog = com.iptvapp.ui.QrCodeDialog.show(
            this,
            title = "Log in from your phone",
            qrText = url,
            description = "QR code to log in from your phone",
            steps = listOf(
                "Point your phone's camera at the code",
                "Fill in the server, username and password your provider sent you",
                "Tap Send to TV",
            ),
            note = "Your phone must be on the same Wi-Fi as this device. The page only works while this code is on screen.",
            onClose = { server.stop() },
        )
    }

    // No account needed on this device at all — see CastRelayManager kdoc. Creates a fresh
    // session, shows its code as a QR (same manual QRCodeWriter pixel-painting TvSettingsActivity
    // already uses for its own QR dialogs), and waits for a sender elsewhere to scan it and push
    // a stream. castConsumed distinguishes "dialog dismissed because playback started" (session
    // already ending on its own terms) from "dialog dismissed by the user backing out" (session
    // never got used, clean it up) so the abandon-cleanup below doesn't double-delete.
    private fun showReceiveCastDialog() {
        castConsumed = false
        lifecycleScope.launch {
            val code = try {
                castRelay.createSession()
            } catch (e: Exception) {
                Snackbar.make(binding.root, "Couldn't start: ${e.message}", Snackbar.LENGTH_LONG).show()
                return@launch
            }
            castSessionCode = code

            val size = 480
            val matrix = com.google.zxing.qrcode.QRCodeWriter().encode(
                code, com.google.zxing.BarcodeFormat.QR_CODE, size, size
            )
            val bitmap = android.graphics.Bitmap.createBitmap(size, size, android.graphics.Bitmap.Config.ARGB_8888)
            for (x in 0 until size) for (y in 0 until size) {
                bitmap.setPixel(x, y, if (matrix[x, y]) android.graphics.Color.BLACK else android.graphics.Color.WHITE)
            }

            val statusText = android.widget.TextView(this@LoginActivity).apply {
                text = "Waiting for a stream to be cast here..."
                setPadding(0, 24, 0, 0)
                gravity = android.view.Gravity.CENTER
                setTextColor(android.graphics.Color.WHITE)
            }
            val container = android.widget.LinearLayout(this@LoginActivity).apply {
                orientation = android.widget.LinearLayout.VERTICAL
                setPadding(32, 32, 32, 32)
                addView(android.widget.ImageView(this@LoginActivity).apply { setImageBitmap(bitmap) })
                addView(statusText)
            }

            val dialog = MaterialAlertDialogBuilder(this@LoginActivity)
                .setTitle("Receive a Cast")
                .setView(container)
                .setNegativeButton("Cancel", null)
                .setOnDismissListener {
                    castListenerRegistration?.remove()
                    castListenerRegistration = null
                    if (!castConsumed) {
                        val abandonedCode = castSessionCode
                        castSessionCode = null
                        if (abandonedCode != null) lifecycleScope.launch { castRelay.endSession(abandonedCode) }
                    }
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

    // Picks a backup file and logs in using ITS saved credentials directly — skips typing
    // server/username/password by hand entirely, unlike restoreLauncher below which only ever
    // runs after a manual login already succeeded. Falls back to showing an error if the file
    // has no usable credentials (an old backup predating serverUrl/username being saved, or a
    // non-MKTV file) rather than silently doing nothing.
    private val restoreFromBackupLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        lifecycleScope.launch {
            try {
                val jsonText = contentResolver.openInputStream(uri)
                    ?.bufferedReader()?.use { it.readText() }
                if (jsonText == null) {
                    showError("Couldn't read that file")
                    return@launch
                }
                val json = JSONObject(jsonText)
                val serverUrl = json.optString("serverUrl", "")
                val username = json.optString("username", "")
                val password = json.optString("password", "")
                if (serverUrl.isEmpty() || username.isEmpty()) {
                    showError("This backup has no saved login — use Scan QR or enter credentials manually")
                    return@launch
                }
                pendingBackupRestoreUri = uri
                binding.etServerUrl.setText(serverUrl)
                binding.etUsername.setText(username)
                binding.etPassword.setText(password)
                viewModel.login(serverUrl, username, password)
            } catch (e: Exception) {
                showError("Restore failed: ${e.message}")
            }
        }
    }

    // Set right before viewModel.login() fires from restoreFromBackupLauncher so
    // observeLoginState's Resource.Success branch can finish the restore (favorites/settings/etc)
    // with the same file instead of prompting askRestoreAfterLogin's separate file picker again.
    private var pendingBackupRestoreUri: Uri? = null

    private fun showM3uImportDialog() {
        val options = arrayOf("Enter M3U URL", "Choose file")
        MaterialAlertDialogBuilder(this)
            .setTitle("Import M3U Playlist")
            .setItems(options) { _, which ->
                if (which == 0) {
                    showM3uUrlDialog()
                } else {
                    m3uFileLauncher.launch(arrayOf("*/*", "text/*", "audio/x-mpegurl"))
                }
            }
            .show()
    }

    private fun showM3uUrlDialog() {
        val input = EditText(this).apply {
            hint = "http://example.com/playlist.m3u"
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI
            setPadding(48, 24, 48, 24)
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("M3U URL")
            .setView(input)
            .setPositiveButton("Import") { _, _ ->
                val url = input.text.toString().trim()
                if (url.isNotEmpty()) {
                    lifecycleScope.launch {
                        setLoading(true)
                        val result = repository.importM3uFromUrl(url)
                        setLoading(false)
                        when (result) {
                            is Resource.Success -> {
                                Snackbar.make(binding.root, "Imported ${result.data} channels", Snackbar.LENGTH_SHORT).show()
                                goToHome()
                            }
                            is Resource.Error -> showError("Import failed: ${result.message}")
                            else -> {}
                        }
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun attemptLogin() {
        val serverUrl = binding.etServerUrl.text.toString().trim()
        val username = binding.etUsername.text.toString().trim()
        val password = binding.etPassword.text.toString().trim()
        val nickname = binding.etNickname.text.toString().trim()
        lifecycleScope.launch { prefs.setServerNickname(nickname) }
        viewModel.login(serverUrl, username, password)
    }

    private fun observeLoginState() {
        lifecycleScope.launch {
            viewModel.loginState.collect { state ->
                when (state) {
                    is Resource.Loading -> setLoading(true)
                    is Resource.Success -> {
                        setLoading(false)
                        val epgUrl = binding.etEpgUrl?.text?.toString()?.trim().orEmpty()
                        if (epgUrl.isNotEmpty()) prefs.setEpgUrl(epgUrl)
                        val backupUri = pendingBackupRestoreUri
                        if (backupUri != null) {
                            pendingBackupRestoreUri = null
                            lifecycleScope.launch {
                                try { restoreBackup(backupUri) } catch (e: Exception) {
                                    android.util.Log.e("RESTORE", "Restore failed", e)
                                }
                                goToHome()
                            }
                        } else {
                            askRestoreAfterLogin()
                        }
                    }
                    is Resource.Error -> {
                        setLoading(false)
                        pendingBackupRestoreUri = null
                        showError(state.message)
                        viewModel.resetState()
                    }
                    null -> setLoading(false)
                }
            }
        }
    }

    private fun askRestoreAfterLogin() {
        MaterialAlertDialogBuilder(this)
            .setTitle("Restore backup?")
            .setMessage("Choose a backup file to restore your favorites and settings, or skip.")
            .setPositiveButton("Choose Backup") { _, _ ->
                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "*/*"
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        putExtra(DocumentsContract.EXTRA_INITIAL_URI, DocumentsContract.buildDocumentUri(
                            "com.android.externalstorage.documents", "primary:"
                        ))
                    }
                }
                restoreLauncher.launch(intent)
            }
            .setNegativeButton("Skip") { _, _ -> goToHome() }
            .setCancelable(false)
            .show()
    }

    private suspend fun restoreBackup(uri: Uri) {
        val jsonText = contentResolver.openInputStream(uri)
            ?.bufferedReader()?.use { it.readText() } ?: return

        val json = JSONObject(jsonText)
        android.util.Log.d("RESTORE", "Restoring from backup")

        // Credentials
        val serverUrl = json.optString("serverUrl", "")
        val username = json.optString("username", "")
        val password = json.optString("password", "")
        if (serverUrl.isNotEmpty() && username.isNotEmpty()) {
            prefs.saveCredentials(serverUrl, username, password)
        }

        // Prefs
        json.optString("epgUrl", "").takeIf { it.isNotEmpty() }?.let { prefs.setEpgUrl(it) }
        json.optString("preferredFormat", "").takeIf { it.isNotEmpty() }?.let { prefs.setPreferredFormat(it) }
        if (json.has("epgAutoRefreshHours")) prefs.setEpgAutoRefreshHours(json.optInt("epgAutoRefreshHours", 0))
        if (json.has("epgRefreshMissingOnly")) prefs.setEpgRefreshMissingOnly(json.optBoolean("epgRefreshMissingOnly", false))
        if (json.has("usaOnlyChannels")) prefs.setUsaOnlyChannels(json.optBoolean("usaOnlyChannels", true))
        if (json.has("showMovies")) prefs.setShowMovies(json.optBoolean("showMovies", true))
        if (json.has("showSeries")) prefs.setShowSeries(json.optBoolean("showSeries", true))

        // Favorite categories
        val favCatArray = json.optJSONArray("favoriteCategoryIds")
        if (favCatArray != null) {
            val ids = (0 until favCatArray.length()).map { favCatArray.getString(it) }.toSet()
            android.util.Log.d("RESTORE", "Restoring ${ids.size} favorite categories")
            prefs.setFavoriteLiveCategoryIds(ids)
        }

        // Favorite channels - store for later since channels may not be in DB yet
        val favChanArray = json.optJSONArray("favoriteChannelIds")
        if (favChanArray != null) {
            val ids = (0 until favChanArray.length()).map { favChanArray.getInt(it) }
            android.util.Log.d("RESTORE", "Saving ${ids.size} favorite channel IDs for later restore")
            // Save as a pending restore list in prefs
            prefs.setPendingFavoriteChannelIds(ids.toSet())
        }

        // Settings → Channel Numbers, and your own channel numbers: given out once this login's
        // channels load (the same wait as the favorites above).
        json.optString("lcnMode", "").takeIf { it.isNotEmpty() }?.let {
            prefs.setLcnMode(com.iptvapp.data.channel.LcnMode.fromId(it))
        }
        if (json.has("directNumberTuning")) prefs.setDirectNumberTuning(json.optBoolean("directNumberTuning", true))
        json.optJSONObject("customChannelNumbers")?.let { obj ->
            val numbers = obj.keys().asSequence().mapNotNull { key: String ->
                val id = key.toIntOrNull() ?: return@mapNotNull null
                val n = obj.optInt(key, 0)
                if (n > 0) id to n else null
            }.toList()
            repository.setPendingCustomChannelNumbers(numbers)
        }

        // App start already scheduled background work from the settings it had then (none, on a
        // fresh install); bring it in line with the restored ones now, not at the next start.
        com.iptvapp.worker.BackgroundWork.syncAll(applicationContext, prefs)

        android.util.Log.d("RESTORE", "Restore complete")
    }

    private fun setLoading(loading: Boolean) {
        binding.btnLogin.isEnabled = !loading
        binding.progressBar.visibility = if (loading) View.VISIBLE else View.GONE
        binding.btnLogin.text = if (loading) "Connecting..." else "Connect"
    }

    private fun showError(message: String?) {
        Snackbar.make(binding.root, message ?: "Error", Snackbar.LENGTH_LONG).show()
    }

    // Same choice as SplashActivity. This always opened the phone home, so a TV's first session
    // after logging in ran the phone UI until the app was next launched.
    private fun goToHome() {
        val homeClass = if (isLargeScreenDevice()) TvHomeActivity::class.java else HomeActivity::class.java
        startActivity(Intent(this, homeClass))
        finish()
    }
}
