package com.example

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.example.data.LocalAccountStore
import com.example.data.TelegramConfigRepository
import com.example.model.Country2Fa
import com.example.viewmodel.MainViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ExampleRobolectricTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun `read app name from context`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val appName = context.getString(R.string.app_name)
        assertEquals("AutoTask", appName)
    }

    @Test
    fun `launches directly into runner and vault without license or admin tabs`() {
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("nav_tab_runner").assertIsDisplayed()
        composeRule.onNodeWithTag("nav_tab_vault").assertIsDisplayed()
        assertEquals(0, composeRule.onAllNodesWithTag("nav_tab_license").fetchSemanticsNodes().size)
        assertEquals(0, composeRule.onAllNodesWithTag("nav_tab_admin").fetchSemanticsNodes().size)

        composeRule.onNodeWithTag("runner_tab_1").assertIsDisplayed()
        composeRule.onNodeWithTag("runner_tab_2").assertIsDisplayed()
        composeRule.onNodeWithTag("runner_tab_3").assertIsDisplayed()
        composeRule.onNodeWithTag("runner_tab_4").assertIsDisplayed()
        composeRule.onNodeWithTag("runner_start_all_button").assertIsDisplayed()

        // Switch to Vault and back to Runner smoothly
        composeRule.onNodeWithTag("nav_tab_vault").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("nav_tab_runner").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("runner_tab_1").assertIsDisplayed()
    }

    @Test
    fun `viewmodel starts and stops tabs without license gate`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val vm = MainViewModel(
            deviceId = "DEV-TEST-001",
            telegramConfigRepository = TelegramConfigRepository(context),
            localAccountStore = LocalAccountStore(context)
        )

        assertEquals(4, vm.tabStates.value.size)
        assertFalse(vm.tabStates.value[0].isRunning)

        vm.startTab(0, "MetaPass123", Country2Fa.BD)
        assertTrue(vm.tabStates.value[0].isRunning)

        vm.stopTab(0)
        assertFalse(vm.tabStates.value[0].isRunning)
    }
}
