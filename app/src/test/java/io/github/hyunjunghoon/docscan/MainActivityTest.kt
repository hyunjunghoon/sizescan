package io.github.hyunjunghoon.docscan

import android.content.ComponentName
import android.content.Context
import android.content.pm.ActivityInfo
import android.view.View
import android.view.Window
import android.widget.PopupMenu
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class MainActivityTest {
    /** Opened again from the launcher, the app returns to the screen it was on (checked for real in ci/robot.py). */
    @Test
    fun openingAgainDoesNotStackASecondScreen() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val info = context.packageManager.getActivityInfo(ComponentName(context, MainActivity::class.java), 0)
        assertEquals(ActivityInfo.LAUNCH_SINGLE_TOP, info.launchMode)
    }

    /** An empty options menu would take the focus, and on Android 10 keys then stop working. */
    @Test
    fun menuKeyOpensNothing() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).get()
        val menu = PopupMenu(activity, View(activity)).menu
        assertFalse(activity.onCreatePanelMenu(Window.FEATURE_OPTIONS_PANEL, menu))
    }
}
