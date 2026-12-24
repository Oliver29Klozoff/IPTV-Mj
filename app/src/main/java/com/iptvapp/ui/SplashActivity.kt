package com.iptvapp.ui

import android.annotation.SuppressLint
import android.content.Intent
import android.os.Bundle
import android.view.animation.AnimationUtils
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.iptvapp.BuildConfig
import com.iptvapp.R
import com.iptvapp.data.local.PreferencesManager
import com.iptvapp.databinding.ActivitySplashBinding
import com.iptvapp.ui.login.LoginActivity
import com.iptvapp.util.versionCodeCompat
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import javax.inject.Inject

@SuppressLint("CustomSplashScreen")
@AndroidEntryPoint
class SplashActivity : com.iptvapp.ui.MktvActivity(), com.iptvapp.screensaver.ScreensaverGate.Never {

    @Inject
    lateinit var prefs: PreferencesManager
    private lateinit var binding: ActivitySplashBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySplashBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.tvVersion?.text = "Version ${BuildConfig.VERSION_NAME}"
        val anim = AnimationUtils.loadAnimation(this, R.anim.splash_in)
        binding.ivSplashLogo.startAnimation(anim)
        binding.tvSplashName.startAnimation(anim)
        // Off the main thread: a package lookup and a file delete.
        lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) { clearCrashLogIfNewVersion() }
        // Only the saved login is needed, to pick Home or Login. The logo stays on screen by itself
        // while that screen is built, so there is no minimum time on top of it.
        lifecycleScope.launch {
            val creds = prefs.credentials.first()
            val intent = if (creds.isLoggedIn) {
                // The Easy home while Easy Mode is on (EasyMode), otherwise the TV or phone home.
                com.iptvapp.data.easy.EasyMode.homeIntent(this@SplashActivity)
            } else {
                Intent(this@SplashActivity, LoginActivity::class.java)
            }
            startActivity(intent)
            finish()
        }
    }

    private fun clearCrashLogIfNewVersion() {
        try {
            val prefs = getSharedPreferences("mktv_prefs", MODE_PRIVATE)
            val pInfo = packageManager.getPackageInfo(packageName, 0)
            val currentCode = pInfo.versionCodeCompat
            val lastCode = prefs.getLong("last_version_code", 0L)
            if (currentCode != lastCode) {
                com.iptvapp.util.CrashLog.clear(this)
                prefs.edit().putLong("last_version_code", currentCode).apply()
            }
        } catch (_: Exception) {}
    }
}
