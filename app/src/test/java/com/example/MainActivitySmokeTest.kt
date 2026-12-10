package com.example

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class MainActivitySmokeTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun `main activity launches renders splash then home and navigates all tabs`() {
        composeRule.waitForIdle()

        // Tick frames so SplashScreen animations + Crossfade finish cleanly
        repeat(45) {
            composeRule.mainClock.advanceTimeBy(50)
            composeRule.waitForIdle()
        }
        composeRule.waitUntil(timeoutMillis = 3000) {
            composeRule.onAllNodesWithTag("norix_splash_screen").fetchSemanticsNodes().isEmpty()
        }
        composeRule.waitForIdle()

        // Home screen primary elements must be displayed
        composeRule.onNodeWithTag("power_connect_button").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("active_server_card").performScrollTo().assertIsDisplayed()

        // Open Logs subscreen and return back to Home
        composeRule.onNodeWithTag("home_logs_button").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("log_screen_back_button").assertIsDisplayed()
        composeRule.onNodeWithTag("log_screen_back_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("power_connect_button").performScrollTo().assertIsDisplayed()

        // Configs tab
        composeRule.onNodeWithTag("nav_tab_configs").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("configs_lazy_column").assertIsDisplayed()
        composeRule.onNodeWithTag("add_config_button").assertIsDisplayed()

        // Proxies tab
        composeRule.onNodeWithTag("nav_tab_proxies").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("proxies_lazy_column").assertIsDisplayed()
        composeRule.onNodeWithTag("add_proxy_button").assertIsDisplayed()

        // Split Tunnel tab
        composeRule.onNodeWithTag("nav_tab_split_tunnel").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("split_mode_all").assertIsDisplayed()

        // Settings tab
        composeRule.onNodeWithTag("nav_tab_settings").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("settings_lang_en").performScrollTo().assertIsDisplayed()
    }
}
