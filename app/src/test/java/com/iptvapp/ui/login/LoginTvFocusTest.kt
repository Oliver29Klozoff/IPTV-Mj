package com.iptvapp.ui.login

import android.app.Application
import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.test.core.app.ApplicationProvider
import com.iptvapp.R
import com.iptvapp.databinding.ActivityLoginBinding
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * TV D-pad focus and accessibility for the login / first-time setup screen: panels are vertical
 * lists so Up/Down walk them top to bottom, the welcome panel starts on a button (no keyboard),
 * the typing order is server → username → password, and every control has a visible focus state.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class LoginTvFocusTest {

    private lateinit var context: Context
    private lateinit var binding: ActivityLoginBinding

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.setTheme(R.style.Theme_IptvApp)
        binding = ActivityLoginBinding.inflate(LayoutInflater.from(context))
    }

    @Test
    fun loginScreenIsScrollableWithFillViewport() {
        assertTrue("ScrollView must enable fillViewport for centered layout on tall screens", binding.root.isFillViewport)
        assertNotNull(binding.scrollLogin)
    }

    @Test
    fun welcomeShowsFirstAndHasNoTextInput() {
        assertEquals(View.VISIBLE, binding.panelWelcome.visibility)
        assertEquals(View.GONE, binding.panelForm.visibility)
        assertEquals(View.GONE, binding.panelProgress.visibility)
        // Nothing on the welcome panel can open the keyboard.
        assertTrue(descendants(binding.panelWelcome).none { it is android.widget.EditText })
    }

    @Test
    fun welcomeOrderPutsPhoneSetupFirstThenTypingThenTheRest() {
        assertEquals(
            listOf(
                R.id.btnLoginFromPhone, R.id.btnEnterDetails, R.id.btnScanQr, R.id.btnOtherOptions,
                R.id.btnPhoneSetupOption, R.id.btnConnectRoost, R.id.btnImportM3u, R.id.btnImportM3uFile, R.id.btnRestoreFromBackup, R.id.btnReceiveCast,
                R.id.btnCopySetup,
                R.id.btnHelp,
            ),
            focusableOrder(binding.panelWelcome),
        )
    }

    @Test
    fun otherOptionsAndExtrasStartFolded() {
        assertEquals(View.GONE, binding.panelOptions.visibility)
        assertEquals(View.GONE, binding.panelAdvanced.visibility)
    }

    @Test
    fun formTypingOrderIsServerUsernamePassword() {
        assertEquals(R.id.etUsername, binding.etServerUrl.nextFocusDownId)
        assertEquals(R.id.etPassword, binding.etUsername.nextFocusDownId)
        assertEquals(R.id.etServerUrl, binding.etUsername.nextFocusUpId)
        assertEquals(R.id.etUsername, binding.etPassword.nextFocusUpId)
        assertEquals(R.id.etEpgUrl, binding.etNickname.nextFocusDownId)
        assertEquals(R.id.etNickname, binding.etEpgUrl.nextFocusUpId)
        assertEquals(
            listOf(
                R.id.btnPasteDetails, R.id.etServerUrl, R.id.etUsername, R.id.etPassword, R.id.btnAdvanced,
                R.id.etNickname, R.id.etEpgUrl, R.id.btnLogin, R.id.btnFormBack,
            ),
            focusableOrder(binding.panelForm),
        )
    }

    @Test
    fun progressOffersWatchLiveFirst() {
        assertEquals(
            listOf(R.id.btnWatchLive, R.id.btnGoHome, R.id.btnStartTour, R.id.btnUseEasyMode, R.id.btnUseDifferent, R.id.btnProgressCancel),
            focusableOrder(binding.panelProgress),
        )
    }

    @Test
    fun allControlsAreFocusable() {
        val controls = descendants(binding.root).filter { it is android.widget.Button || it is android.widget.EditText }
        assertTrue(controls.size >= 20)
        for (c in controls) assertTrue("${context.resources.getResourceEntryName(c.id)} must be focusable for D-pad", c.isFocusable)
    }

    @Test
    fun statusAndErrorsAreAnnouncedToTalkBack() {
        assertEquals(View.ACCESSIBILITY_LIVE_REGION_ASSERTIVE, binding.tvFormError.accessibilityLiveRegion)
        assertEquals(View.ACCESSIBILITY_LIVE_REGION_POLITE, binding.tvPasteResult.accessibilityLiveRegion)
        assertEquals(View.ACCESSIBILITY_LIVE_REGION_POLITE, binding.tvProgressTitle.accessibilityLiveRegion)
        assertNotNull(binding.tilPassword.endIconContentDescription)
    }

    @Test
    fun fieldsHaveVisibleLabelsAndExamples() {
        assertEquals(context.getString(R.string.login_server_hint), binding.tilServerUrl.hint)
        assertEquals(context.getString(R.string.login_server_example), binding.tilServerUrl.helperText)
        assertEquals(context.getString(R.string.login_username_hint), binding.tilUsername.hint)
        assertEquals(context.getString(R.string.login_password_hint), binding.tilPassword.hint)
        // Words a beginner doesn't need stay off the main path.
        for (id in listOf(R.string.login_welcome_body, R.string.login_form_hint, R.string.login_server_hint, R.string.login_help_body)) {
            val s = context.getString(id)
            assertTrue(!s.contains("Xtream") && !s.contains("EPG") && !s.contains("XMLTV"))
        }
    }

    @Test
    fun focusColorStateListsProvideDistinctHighlights() {
        val focused = intArrayOf(android.R.attr.state_focused)
        val plain = intArrayOf()
        for (res in listOf(
            R.color.login_input_box_stroke, R.color.login_input_box_bg, R.color.login_btn_primary_bg,
            R.color.login_btn_primary_stroke, R.color.login_btn_secondary_bg, R.color.login_btn_secondary_stroke,
        )) {
            val csl = ContextCompat.getColorStateList(context, res)
            assertNotNull(csl)
            assertNotEquals(
                "${context.resources.getResourceEntryName(res)} must differ under focus",
                csl!!.getColorForState(plain, 0),
                csl.getColorForState(focused, 0),
            )
        }
    }

    @Test
    fun unfocusedFieldLabelsAreReadableOnTheLightBoxes() {
        val label = android.graphics.Color.parseColor("#3F6699")
        listOf(binding.tilServerUrl, binding.tilNickname, binding.tilUsername, binding.tilPassword, binding.tilEpgUrl)
            .forEach { til -> assertEquals(label, til.defaultHintTextColor?.defaultColor) }
    }

    private fun descendants(v: View): List<View> =
        if (v is ViewGroup) listOf(v) + (0 until v.childCount).flatMap { descendants(v.getChildAt(it)) } else listOf(v)

    /** Focusable controls in layout order (the order a vertical D-pad walk visits them). */
    private fun focusableOrder(root: View): List<Int> =
        descendants(root).filter { (it is android.widget.Button || it is android.widget.EditText) && it.isFocusable }.map { it.id }
}
