package com.vsultra.app

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import com.vsultra.app.domain.AppRoute
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class MainActivityNavigationTest {
    @get:Rule
    val composeTestRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun `app routes serialize cleanly and main tabs navigate without crashes`() {
        val route = AppRoute.WorkspaceWebView(profileId = "srv_remote_primary", overrideUrl = "http://127.0.0.1:8900/preview/ws/index.html")
        val encoded = Json.encodeToString(route)
        val decoded = Json.decodeFromString<AppRoute.WorkspaceWebView>(encoded)
        assertEquals(route, decoded)

        composeTestRule.waitUntil(timeoutMillis = 15_000L) {
            composeTestRule.onAllNodesWithTag("launch_in_app_button").fetchSemanticsNodes().isNotEmpty()
        }

        composeTestRule.onNodeWithTag("nav_terminal").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("terminal_command_input").assertIsDisplayed()

        composeTestRule.onNodeWithTag("nav_files").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("workspace_search_input").assertIsDisplayed()

        composeTestRule.onNodeWithTag("nav_ai_chat").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("ai_chat_input").assertIsDisplayed()

        composeTestRule.onNodeWithTag("nav_settings").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("settings_lazy_column").performScrollToNode(hasTestTag("create_backup_button"))
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("create_backup_button").assertIsDisplayed()

        composeTestRule.onNodeWithTag("nav_servers").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("launch_in_app_button").assertIsDisplayed()
    }
}
