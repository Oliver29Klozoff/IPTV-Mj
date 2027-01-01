package com.iptvapp.ui.roost

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import androidx.activity.viewModels
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewModelScope
import com.iptvapp.data.roost.RoostConnector
import com.iptvapp.data.roost.RoostConnector.Answer
import com.iptvapp.databinding.ActivityConnectRoostBinding
import com.iptvapp.util.CredentialParser
import com.iptvapp.util.LoginShareCode
import com.iptvapp.util.PhoneLoginServer
import com.iptvapp.util.rethrowIfCancelled
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

/** A check or a save under way, and what came of it; kept through a turn of the screen. */
@HiltViewModel
class ConnectRoostViewModel @Inject constructor(private val connector: RoostConnector) : ViewModel() {
    class Login(val username: String, val password: String)

    data class State(
        val busy: String? = null,
        /** To fill the empty form with, once. */
        val existing: RoostConnector.Existing? = null,
        val message: String? = null,
        /** One address works, the other doesn't: waiting for a yes. */
        val ask: String? = null,
        val saved: RoostConnector.Saved? = null,
        /** For the login screen: sign in at this address. */
        val signIn: String? = null,
        /** Where Roost answers on this network, until the form has taken one. */
        val found: List<String>? = null,
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state
    private var tested: RoostConnector.Tested? = null
    private var login: Login? = null
    private var forLogin = false

    init { viewModelScope.launch { val e = try { connector.existing() } catch (e: Exception) { rethrowIfCancelled(e); null }; _state.update { it.copy(existing = e) } } }

    fun filled() = _state.update { it.copy(existing = null) }

    fun find(context: Context) = work("Looking for Roost on your network…") {
        when (val r = com.iptvapp.data.roost.RoostFinder.find(context.applicationContext)) {
            com.iptvapp.data.roost.RoostFinder.Result.NoNetwork -> _state.update { it.copy(message = "Connect this device to your home Wi-Fi first, then try again.") }
            is com.iptvapp.data.roost.RoostFinder.Result.Found -> _state.update {
                if (r.addresses.isEmpty()) it.copy(message = "No Roost found on this network. Check that Roost is running on your computer, and that this device is on the same network, not guest Wi-Fi.")
                else it.copy(found = r.addresses, message = if (r.addresses.size == 1) "Found Roost at ${r.addresses[0]}." else null)
            }
        }
    }
    fun took() = _state.update { it.copy(found = null) }

    fun connect(home: String, away: String, username: String, password: String, forLogin: Boolean) = work("Checking the addresses…") {
        this.forLogin = forLogin
        login = Login(username, password)
        val t = connector.test(home, away, username, password)
        tested = t
        val told = listOfNotNull("At home: ${words(t.home.answer, atHome = true)}", t.away?.let { "Away: ${words(it.answer, atHome = false)}" }).joinToString("\n")
        when {
            t.refused || !t.works -> _state.update { it.copy(message = told) }
            t.allWell -> save()
            else -> _state.update { it.copy(message = told, ask = told) }
        }
    }

    fun saveAnyway() { _state.update { it.copy(ask = null) }; work("Saving…") { save() } }
    fun dontSave() = _state.update { it.copy(ask = null) }

    private suspend fun save() {
        val t = tested ?: return
        val l = login ?: return
        // Leaving the screen must not stop it between the address and the login.
        withContext(NonCancellable) {
            if (forLogin) { connector.saveRoute(t); _state.update { it.copy(signIn = t.home.url) } }
            else { val s = connector.save(t, l.username, l.password); _state.update { it.copy(saved = s) } }
        }
    }

    private fun work(busy: String, block: suspend () -> Unit) {
        if (_state.value.busy != null) return
        _state.update { it.copy(busy = busy, message = null) }
        viewModelScope.launch {
            try {
                block()
            } catch (e: Exception) {
                rethrowIfCancelled(e)
                android.util.Log.e("ConnectRoost", "failed: ${e.javaClass.simpleName}")
                _state.update { it.copy(message = "That didn't work. Try again.") }
            } finally {
                _state.update { it.copy(busy = null) }
            }
        }
    }

    companion object {
        fun words(a: Answer, atHome: Boolean) = when (a) {
            Answer.OK -> "works."
            Answer.WRONG_LOGIN -> "Roost doesn't accept this username and password. Check them in Roost, under People."
            Answer.ACCOUNT_OFF -> "this login is off or has expired. Check it in Roost, under People."
            Answer.NOT_HOME -> "Roost only answers its own home network here."
            Answer.NOT_ROOST -> if (atHome) "something answers, but it isn't Roost. Check the address and the number after the colon." else "something answers, but not with your channels. Check the address."
            Answer.NO_ANSWER -> if (atHome) "no answer. That's normal if you aren't home now. Otherwise check the address, and that Roost is running." else "no answer. Check the address and your internet."
        }
    }
}

/** One Roost server with an address at home and one away from it, set up once. */
@AndroidEntryPoint
class ConnectRoostActivity : com.iptvapp.ui.MktvActivity() {
    private lateinit var binding: ActivityConnectRoostBinding
    private val vm: ConnectRoostViewModel by viewModels()
    private var dialog: AlertDialog? = null
    private val forLogin get() = intent.getBooleanExtra(FOR_LOGIN, false)
    private var phoneServer: PhoneLoginServer? = null
    private var phoneDialog: AlertDialog? = null
    /** The code last pasted on the phone's page: the page itself only sends the home address back. */
    @Volatile private var pasted: LoginShareCode.Login? = null

    private val scanner = registerForActivityResult(ScanContract()) { result ->
        val login = LoginShareCode.decode(result.contents ?: return@registerForActivityResult)
        if (login == null) say("That isn't an MKTV code. On the other device: Settings, Roost, Share Roost with another device.")
        else take(login)
    }
    private val camera = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) scan() else say("MKTV needs the camera to scan the code.")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityConnectRoostBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.btnBack.setOnClickListener { finish() }
        binding.btnConnect.setOnClickListener { connect() }
        binding.btnFind.setOnClickListener { hideKeyboard(); vm.find(this) }
        // The login screen offers both itself.
        binding.fromDevice.visibility = if (forLogin) View.GONE else View.VISIBLE
        val hasCamera = packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_CAMERA_ANY)
        binding.btnScan.visibility = if (hasCamera) View.VISIBLE else View.GONE
        if (!forLogin) binding.btnBack.nextFocusDownId = if (hasCamera) binding.btnScan.id else binding.btnUsePhone.id
        binding.btnScan.setOnClickListener {
            val granted = androidx.core.content.ContextCompat.checkSelfPermission(this, android.Manifest.permission.CAMERA) == android.content.pm.PackageManager.PERMISSION_GRANTED
            if (granted) scan() else camera.launch(android.Manifest.permission.CAMERA)
        }
        binding.btnUsePhone.setOnClickListener { usePhone() }
        binding.etPassword.setOnEditorActionListener { _, action, _ -> if (action == EditorInfo.IME_ACTION_DONE) { hideKeyboard(); connect(); true } else false }
        binding.cbShow.setOnCheckedChangeListener { _, on ->
            binding.etPassword.transformationMethod = if (on) null else android.text.method.PasswordTransformationMethod.getInstance()
            binding.etPassword.setSelection(binding.etPassword.text.length)
        }
        lifecycleScope.launch { repeatOnLifecycle(Lifecycle.State.STARTED) { vm.state.collect(::show) } }
    }

    override fun onDestroy() {
        dialog?.setOnDismissListener(null)
        dialog?.dismiss()
        phoneServer?.stop()
        super.onDestroy()
    }

    /** On a TV the line is below the screen's edge: brought into view with the button above it. */
    private fun say(text: String) {
        binding.status.text = text
        binding.status.post { binding.status.requestRectangleOnScreen(android.graphics.Rect(0, 0, binding.status.width, binding.status.height), true) }
    }

    private fun hideKeyboard() {
        (getSystemService(Context.INPUT_METHOD_SERVICE) as? android.view.inputmethod.InputMethodManager)?.hideSoftInputFromWindow(binding.root.windowToken, 0)
    }

    private fun scan() = scanner.launch(ScanOptions().apply {
        setDesiredBarcodeFormats(ScanOptions.QR_CODE)
        setPrompt("Scan the code shown on your other MKTV device")
        setBeepEnabled(false)
        setOrientationLocked(true)
    })

    /** From another device: fills the form, and checks it at once. */
    private fun take(login: LoginShareCode.Login) {
        if (vm.state.value.busy != null) return
        binding.etHome.setText(login.serverUrl); binding.etAway.setText(login.away)
        binding.etUsername.setText(login.username); binding.etPassword.setText(login.password)
        connect()
    }

    /** For a TV or car box: a page on this device's Wi-Fi address, where the copied login is pasted on the phone. */
    private fun usePhone() {
        if (phoneDialog != null || vm.state.value.busy != null) return
        pasted = null
        val tv = resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_TYPE_MASK == android.content.res.Configuration.UI_MODE_TYPE_TELEVISION
        val server = PhoneLoginServer(isTv = tv, decodeShare = { raw ->
            LoginShareCode.decode(raw)?.let { pasted = it; CredentialParser.ShareLogin(it.serverUrl, it.username, it.password) }
        })
        val url = server.start(this) { login ->
            runOnUiThread {
                // Closed while it was on its way: nothing is used.
                if (isFinishing || isDestroyed || phoneServer !== server) return@runOnUiThread
                val away = pasted?.takeIf { com.iptvapp.data.roost.ServerRoutes.sameServer(it.serverUrl, login.serverUrl) }?.away.orEmpty()
                phoneDialog?.dismiss()
                take(LoginShareCode.Login(login.serverUrl, login.username, login.password, away))
            }
        }
        if (url == null) { say("Connect this device to Wi-Fi or Ethernet first, then try again."); return }
        phoneServer = server
        phoneDialog = com.iptvapp.ui.QrCodeDialog.show(
            this,
            title = "Use your phone",
            qrText = url,
            description = "QR code to send your Roost from your phone",
            steps = listOf(
                "On your phone open MKTV, Settings, Roost, Share Roost with another device, and tap Copy login",
                "Open your phone's camera and point it at this code, then tap the link",
                "Tap Paste it instead, paste, and tap Find my login details",
                if (tv) "Tap Send to TV" else "Tap Send login",
            ),
            note = "Your phone must be on the same Wi-Fi as this device" + (if (tv) "" else ", or be the hotspot it uses") + ". The code works for 15 minutes, only while it's on screen.",
            onClose = {
                server.stop()
                if (phoneServer === server) { phoneServer = null; phoneDialog = null }
                if (!isFinishing) binding.btnUsePhone.requestFocus()
            },
        )
    }

    private fun connect() {
        fun EditText.value() = text.toString().trim()
        val home = binding.etHome
        val away = binding.etAway
        val wrong = when {
            home.value().isEmpty() -> home to "Enter the address of Roost at home."
            RoostConnector.problem(home.value()) != null -> home to RoostConnector.problem(home.value())!!
            away.value().isNotEmpty() && RoostConnector.problem(away.value()) != null -> away to RoostConnector.problem(away.value())!!
            binding.etUsername.value().isEmpty() -> binding.etUsername to "Enter the username from Roost."
            binding.etPassword.value().isEmpty() -> binding.etPassword to "Enter the password from Roost."
            else -> null
        }
        if (wrong != null) { say(wrong.second); wrong.first.requestFocus(); return }
        vm.connect(home.value(), away.value(), binding.etUsername.value(), binding.etPassword.value(), forLogin)
    }

    private fun show(s: ConnectRoostViewModel.State) {
        s.existing?.let {
            if (binding.etHome.text.isEmpty() && binding.etUsername.text.isEmpty()) {
                binding.etHome.setText(it.home); binding.etAway.setText(it.away)
                binding.etUsername.setText(it.username); binding.etPassword.setText(it.password)
            }
            vm.filled()
        }
        (s.busy ?: s.message)?.let(::say)
        s.found?.let { all ->
            vm.took()
            fun use(address: String) {
                binding.etHome.setText(address)
                (if (binding.etUsername.text.isEmpty()) binding.etUsername else binding.btnConnect).requestFocus()
            }
            if (all.size == 1) use(all[0])
            else AlertDialog.Builder(this).setTitle("Which one is yours?").setItems(all.toTypedArray()) { _, i -> use(all[i]) }.setNegativeButton("Cancel", null).show()
        }
        binding.progress.visibility = if (s.busy != null) View.VISIBLE else View.INVISIBLE
        if (s.ask != null && dialog == null) {
            dialog = AlertDialog.Builder(this).setTitle("Save it anyway?")
                .setMessage("${s.ask}\n\nMKTV can save both and use the one that works.")
                .setPositiveButton("Save") { _, _ -> vm.saveAnyway() }
                .setNegativeButton("Go back") { _, _ -> vm.dontSave() }
                .setOnCancelListener { vm.dontSave() }
                .setOnDismissListener { dialog = null }.show()
        }
        val done = Intent()
        when {
            s.signIn != null -> done.putExtra(HOME, s.signIn).putExtra(USERNAME, binding.etUsername.text.toString().trim()).putExtra(PASSWORD, binding.etPassword.text.toString().trim())
            s.saved != null -> done.putExtra(INDEX, s.saved.index).putExtra(IS_NEW, s.saved.isNew).putExtra(RELOAD_MAIN, s.saved.reloadMain)
            else -> return
        }
        setResult(Activity.RESULT_OK, done)
        finish()
    }

    companion object {
        private const val FOR_LOGIN = "for_login"
        const val HOME = "home"
        const val USERNAME = "username"
        const val PASSWORD = "password"
        const val INDEX = "index"
        const val IS_NEW = "is_new"
        const val RELOAD_MAIN = "reload_main"
        fun intent(context: Context, forLogin: Boolean = false) = Intent(context, ConnectRoostActivity::class.java).putExtra(FOR_LOGIN, forLogin)
    }
}
