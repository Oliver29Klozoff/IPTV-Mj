package com.iptvapp.support

import android.app.Activity
import android.app.Application
import android.text.InputType
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Remote Control's screen reader and key/tap handling on real views. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SupportRemoteAndroidTest {

    private var clicks = mutableListOf<String>()

    private fun screen(withPassword: Boolean = false): Pair<Activity, LinearLayout> {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = controller.get()
        val root = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        fun button(t: String) = Button(activity).apply { text = t; isFocusable = true; isFocusableInTouchMode = true; setOnClickListener { clicks += t }; root.addView(this) }
        button("Playback")
        button("Log out")
        button("Account: joe")
        if (withPassword) root.addView(EditText(activity).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setText("hunter2")
        })
        activity.setContentView(root)
        controller.visible().windowFocusChanged(true)
        FamilySupport.useFrontForTest(activity)
        if (SupportRemoteAndroid.privateWords == null) SupportRemoteAndroid.privateWords = emptyList()
        return activity to root
    }

    @After
    fun tearDown() {
        FamilySupport.useFrontForTest(null)
        SupportRemoteAndroid.privateWords = null
    }

    @Test
    fun readsTheScreenWithoutLogins() {
        SupportRemoteAndroid.privateWords = listOf("joe")
        screen()
        val sc = SupportRemoteAndroid.screen()
        assertNull(sc.lock)
        val labels = sc.items.map { it.label }
        assertTrue(labels.toString(), labels.contains("Playback"))
        assertTrue(labels.contains("Log out"))
        assertFalse(labels.toString(), labels.any { it.contains("joe") })
    }

    @Test
    fun aPasswordFieldLocksTheScreen() {
        screen(withPassword = true)
        val sc = SupportRemoteAndroid.screen()
        assertNotNull(sc.lock)
        assertTrue(sc.items.isEmpty())
        assertTrue(SupportRemoteAndroid.press(SupportKey.DOWN) is PressResult.Refused)
    }

    @Test
    fun logOutNeedsTheirYesAndOrdinaryItemsJustWork() {
        screen()
        val sc = SupportRemoteAndroid.screen()
        val playback = sc.items.indexOfFirst { it.label == "Playback" }
        val logout = sc.items.indexOfFirst { it.label == "Log out" }
        assertEquals(PressResult.Done, SupportRemoteAndroid.tap(sc.id, playback))
        assertEquals(listOf("Playback"), clicks)
        val r = SupportRemoteAndroid.tap(sc.id, logout)
        assertTrue(r is PressResult.Confirm)
        assertEquals(listOf("Playback"), clicks)
        assertNull(SupportRemoteAndroid.confirm((r as PressResult.Confirm).token))
        assertEquals(listOf("Playback", "Log out"), clicks)
        assertNotNull("a token works once", SupportRemoteAndroid.confirm(r.token))
    }

    @Test
    fun aConfirmedPressIsRefusedIfAPasswordFieldAppearedMeanwhile() {
        val (activity, root) = screen()
        val sc = SupportRemoteAndroid.screen()
        val r = SupportRemoteAndroid.tap(sc.id, sc.items.indexOfFirst { it.label == "Log out" }) as PressResult.Confirm
        root.addView(EditText(activity).apply { inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD })
        assertNotNull(SupportRemoteAndroid.confirm(r.token))
        assertTrue(clicks.isEmpty())
    }

    @Test
    fun numbersCantTypeIntoAField() {
        val (activity, root) = screen()
        val field = EditText(activity).apply { isFocusableInTouchMode = true }
        root.addView(field)
        field.requestFocus()
        assertTrue(SupportRemoteAndroid.press(SupportKey.D5) is PressResult.Refused)
        assertTrue(SupportRemoteAndroid.press(SupportKey.OK) is PressResult.Refused)
        assertEquals("", field.text.toString())
    }

    @Test
    fun okOnAFocusedLogOutAlsoAsks() {
        val (activity, root) = screen()
        val got = root.getChildAt(1).requestFocus()
        val r = SupportRemoteAndroid.press(SupportKey.OK)
        assertTrue("focus=$got current=${activity.currentFocus} result=$r clicks=$clicks", r is PressResult.Confirm)
        assertTrue(clicks.isEmpty())
    }

    @Test
    fun anOldScreenCantBeTapped() {
        val (_, root) = screen()
        val sc = SupportRemoteAndroid.screen()
        root.removeViewAt(0)
        SupportRemoteAndroid.screen()
        assertTrue(SupportRemoteAndroid.tap(sc.id, 0) is PressResult.Refused)
    }

    @Test
    fun aRelabelledItemIsntTappedBeforeTheNextScreenCheck() {
        val (_, root) = screen()
        val sc = SupportRemoteAndroid.screen()
        (root.getChildAt(0) as Button).text = "Delete everything"
        assertTrue(SupportRemoteAndroid.tap(sc.id, 0) is PressResult.Refused)
        assertTrue(clicks.isEmpty())
    }

    @Test
    fun aConfirmedItemThatWasDisabledMeanwhileIsntPressed() {
        val (_, root) = screen()
        val sc = SupportRemoteAndroid.screen()
        val r = SupportRemoteAndroid.tap(sc.id, sc.items.indexOfFirst { it.label == "Log out" }) as PressResult.Confirm
        root.getChildAt(1).isEnabled = false
        assertNotNull(SupportRemoteAndroid.confirm(r.token))
        assertTrue(clicks.isEmpty())
    }

    @Test
    fun anUnchangedScreenStillTaps() {
        screen()
        val sc = SupportRemoteAndroid.screen()
        assertEquals(PressResult.Done, SupportRemoteAndroid.tap(sc.id, sc.items.indexOfFirst { it.label == "Playback" }))
        assertEquals(listOf("Playback"), clicks)
    }

    @Test
    fun nothingIsSharedUntilTheWordsToHideAreLoaded() {
        screen()
        SupportRemoteAndroid.privateWords = null
        assertNotNull(SupportRemoteAndroid.screen().lock)
        assertTrue(SupportRemoteAndroid.screen().items.isEmpty())
        assertTrue(SupportRemoteAndroid.press(SupportKey.OK) is PressResult.Refused)
    }

    @Test
    fun aConfirmedItemThatChangedMeanwhileIsntPressed() {
        val (_, root) = screen()
        val sc = SupportRemoteAndroid.screen()
        val r = SupportRemoteAndroid.tap(sc.id, sc.items.indexOfFirst { it.label == "Log out" }) as PressResult.Confirm
        (root.getChildAt(1) as Button).text = "Delete all recordings"
        assertNotNull(SupportRemoteAndroid.confirm(r.token))
        assertTrue(clicks.isEmpty())
    }

    @Test
    fun aConfirmedItemThatsUnchangedIsPressed() {
        screen()
        val sc = SupportRemoteAndroid.screen()
        val r = SupportRemoteAndroid.tap(sc.id, sc.items.indexOfFirst { it.label == "Log out" }) as PressResult.Confirm
        assertNull(SupportRemoteAndroid.confirm(r.token))
        assertEquals(listOf("Log out"), clicks)
    }

    @Test
    fun aTapAfterMovingToAnotherScreenWithTheSameItemIsRefused() {
        screen()
        val sc = SupportRemoteAndroid.screen()
        val playback = sc.items.indexOfFirst { it.label == "Playback" }
        screen() // a new copy of the screen, same words
        assertTrue(SupportRemoteAndroid.tap(sc.id, playback) is PressResult.Refused)
        assertTrue(clicks.isEmpty())
    }

    @Test
    fun aTapStillWorksWhenOnlyTheFocusMoved() {
        val (_, root) = screen()
        val sc = SupportRemoteAndroid.screen()
        root.getChildAt(2).requestFocus()
        assertEquals(PressResult.Done, SupportRemoteAndroid.tap(sc.id, sc.items.indexOfFirst { it.label == "Playback" }))
        assertEquals(listOf("Playback"), clicks)
    }

    @Test
    fun aRebuiltListWithTheSameWordsIsntTapped() {
        val (activity, root) = screen()
        val sc = SupportRemoteAndroid.screen()
        val playback = sc.items.indexOfFirst { it.label == "Playback" }
        root.removeViewAt(0)
        root.addView(Button(activity).apply { text = "Playback"; isFocusable = true; isFocusableInTouchMode = true; setOnClickListener { clicks += "new" } }, 0)
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals(sc.items.map { it.label }, SupportRemoteAndroid.screen().items.map { it.label })
        assertTrue(SupportRemoteAndroid.tap(sc.id, playback) is PressResult.Refused)
        assertTrue(clicks.isEmpty())
    }

    @Test
    fun aShortLoginIsHiddenOnlyWhereItStandsAlone() {
        val (activity, root) = screen()
        root.addView(Button(activity).apply { text = "Provider: jo"; isFocusable = true; isFocusableInTouchMode = true })
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        SupportRemoteAndroid.privateWords = listOf("jo")
        val labels = SupportRemoteAndroid.screen().items.map { it.label }
        assertTrue(labels.toString(), labels.any { it.contains("[hidden]") && !it.contains(" jo") })
        assertTrue(labels.toString(), labels.any { it.contains("Account: joe") })
    }

    @Test
    fun aLoginThatSpellsLogOutStillNeedsTheirYes() {
        screen()
        SupportRemoteAndroid.privateWords = listOf("log out")
        val sc = SupportRemoteAndroid.screen()
        val i = sc.items.indexOfFirst { it.label == "[hidden]" }
        assertTrue(sc.items.toString(), i >= 0)
        assertTrue(SupportRemoteAndroid.tap(sc.id, i) is PressResult.Confirm)
        assertTrue(clicks.isEmpty())
    }

    @Test
    fun backCantCloseMktvsLastScreen() {
        val (activity, _) = screen()
        if (activity.isTaskRoot) assertTrue(SupportRemoteAndroid.press(SupportKey.BACK) is PressResult.Refused)
    }

    @Test
    fun nothingWorksWithoutMktvInFront() {
        FamilySupport.useFrontForTest(null)
        assertNotNull(SupportRemoteAndroid.screen().lock)
        assertTrue(SupportRemoteAndroid.press(SupportKey.OK) is PressResult.Refused)
    }
}
