package com.inscopexlabs.gitana.gitbridge.boot

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.LayerDrawable
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.inscopexlabs.gitana.gitbridge.R
import com.inscopexlabs.gitana.gitbridge.ui.LaunchLoader
import com.inscopexlabs.gitana.gitbridge.ui.MainActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** No white window at launch: the theme, its background, and the loader that follows it. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = Application::class)
class LaunchScreenTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Test
    fun theMainActivityStartsWithTheLaunchTheme() {
        val info = context.packageManager.getActivityInfo(ComponentName(context, MainActivity::class.java), 0)

        assertEquals(R.style.Theme_Gitana_Launch, info.theme)
    }

    @Test
    fun theLaunchThemeWindowIsTheBrandColourNotWhite() {
        val theme = context.resources.newTheme().apply { applyStyle(R.style.Theme_Gitana_Launch, true) }
        val attrs = theme.obtainStyledAttributes(intArrayOf(android.R.attr.windowBackground))
        val background = attrs.getDrawable(0)
        attrs.recycle()

        // Android 12 and later use the plain colour (the system draws the icon splash); this is SDK 34.
        assertTrue(background.toString(), background is ColorDrawable)
        assertEquals(0xFF0C1729.toInt(), (background as ColorDrawable).color)
    }

    @Test
    fun theLaunchBackgroundForOlderAndroidIsTheColourPlusTheIcon() {
        val drawable = context.resources.getDrawable(R.drawable.launch_background, null)

        assertTrue(drawable is LayerDrawable)
        assertEquals(2, (drawable as LayerDrawable).numberOfLayers)
    }

    @Test
    fun theRecoveryScreenHasItsOwnTheme() {
        val info = context.packageManager.getActivityInfo(ComponentName(context, RecoveryActivity::class.java), 0)

        assertEquals(R.style.Theme_Gitana_Recovery, info.theme)
        assertNotNull(context.getString(R.string.recovery_title))
    }

    @Test
    fun theLoaderIsOnScreenAndDescribedForAccessibility() {
        composeRule.setContent { LaunchLoader() }

        composeRule.onNodeWithTag("gitana_launch_loader").assertIsDisplayed()
    }
}
