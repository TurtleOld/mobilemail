package com.mobilemail.ui.messages

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mobilemail.data.sync.OfflineQueueStats
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MessagesQueueCountersTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `queue counters display pending and attention counts from messages state`() {
        val stats = OfflineQueueStats(
            pendingCount = 4,
            failedCount = 1,
            permanentFailedCount = 1,
            totalCount = 7,
            unknownOutcomeCount = 1
        )
        val uiState = MessagesUiState().withQueueStats(stats)

        composeRule.setContent {
            MaterialTheme {
                MessagesQueueCountersBar(uiState = uiState)
            }
        }

        composeRule.onNodeWithText("В очереди: 5").assertIsDisplayed()
        composeRule.onNodeWithText("Требуют внимания: 2").assertIsDisplayed()
    }
}
