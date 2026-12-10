package com.pocketai.pocket.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class OnboardingScreenTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun continueToChatWorksWithoutAnySpecialAccess() {
        var completed = false
        composeRule.setContent {
            MaterialTheme {
                OnboardingScreen(onComplete = { completed = true })
            }
        }

        composeRule.onNodeWithText("Accessibility service (optional)").assertIsDisplayed()
        composeRule.onNodeWithText("Display over other apps (optional)").assertIsDisplayed()
        composeRule.onNodeWithText("Continue to chat").assertIsDisplayed().performClick()
        assertTrue(completed)
    }

    @Test
    fun privacyDisclosureIsShownBeforeAccess() {
        composeRule.setContent {
            MaterialTheme {
                OnboardingScreen(onComplete = {})
            }
        }

        composeRule.onNodeWithText("Before you enable access", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("root-like", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("You can start chatting right away.", substring = true).assertIsDisplayed()
    }
}
