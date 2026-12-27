package com.neatcode.tabgreater.ui.watchlist

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import com.neatcode.tabgreater.core.exchange.ExchangeFailureKind
import com.neatcode.tabgreater.core.live.PriceRequestProblem
import com.neatcode.tabgreater.core.model.MarketKey
import com.neatcode.tabgreater.ui.components.TGAppBar
import com.neatcode.tabgreater.ui.theme.TabGreaterTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class PriceStatusUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun everyStatusKeepsHeaderAndContentAtTheSamePosition() {
        val status = mutableStateOf(PriceRefreshStatus.CURRENT)
        var clicks = 0
        compose.setContent {
            TabGreaterTheme {
                Column(Modifier.fillMaxSize()) {
                    TGAppBar { PriceStatusButton(status.value) { clicks++ } }
                    Text("Content below header", Modifier.testTag("contentOrigin"))
                }
            }
        }
        val button = compose.onNodeWithContentDescription("Show price status")
        val content = compose.onNodeWithTag("contentOrigin")
        val buttonBounds = button.fetchSemanticsNode().boundsInRoot
        val contentBounds = content.fetchSemanticsNode().boundsInRoot
        PriceRefreshStatus.entries.forEach { next ->
            compose.runOnIdle { status.value = next }
            button.assertHasClickAction().performClick()
            assertEquals(buttonBounds, button.fetchSemanticsNode().boundsInRoot)
            assertEquals(contentBounds, content.fetchSemanticsNode().boundsInRoot)
        }
        compose.runOnIdle { assertEquals(PriceRefreshStatus.entries.size, clicks) }
    }

    @Test fun headerAnnouncesTheCurrentNetworkProblemWithoutOpeningDetails() {
        val status = mutableStateOf(PriceRefreshStatus.CURRENT)
        val network = mutableStateOf(PriceConnection.ONLINE)
        compose.setContent {
            TabGreaterTheme { PriceStatusButton(status.value, network.value) {} }
        }
        val button = compose.onNodeWithContentDescription("Show price status")
        fun description() = button.fetchSemanticsNode().config[SemanticsProperties.StateDescription]
        assertEquals("Prices confirmed", description())
        compose.runOnIdle {
            network.value = PriceConnection.AIRPLANE
            status.value = PriceRefreshStatus.ERROR
        }
        assertEquals("Airplane mode is on", description())
        compose.runOnIdle { network.value = PriceConnection.OFFLINE }
        assertEquals("No network connection", description())
        compose.runOnIdle {
            network.value = PriceConnection.ONLINE
            status.value = PriceRefreshStatus.REFRESHING
        }
        assertEquals("Refreshing prices…", description())
        compose.runOnIdle { status.value = PriceRefreshStatus.CURRENT }
        assertEquals("Prices confirmed", description())
    }

    @Test fun longPressExplainsTheIconWithoutOpeningDetails() {
        var clicks = 0
        compose.setContent {
            TabGreaterTheme { PriceStatusButton(PriceRefreshStatus.CURRENT) { clicks++ } }
        }
        compose.onNodeWithContentDescription("Show price status").performTouchInput { longClick() }
        compose.onNodeWithText("Price status").assertIsDisplayed()
        compose.runOnIdle { assertEquals(0, clicks) }
    }

    @Test fun sharedConnectionAdviceChangesWithoutClosingTheSheet() {
        val connection = mutableStateOf<PriceConnection?>(PriceConnection.AIRPLANE)
        val issues = listOf("BTC", "ETH", "SOL").map {
            PriceRefreshIssue(
                MarketKey("binance:$it/USDT"), PriceIssueKind.ERROR,
                failure = ExchangeFailureKind.TRANSIENT, requestProblem = PriceRequestProblem.DNS,
            )
        }
        compose.setContent {
            TabGreaterTheme {
                PriceStatusSheet(
                    status = PriceRefreshStatus.ERROR, issues = issues, connection = connection.value,
                    refreshInProgress = false, onRetry = {}, onDismiss = {},
                )
            }
        }
        compose.onNodeWithText("Airplane mode is on").assertIsDisplayed()
        compose.onNodeWithText("Connect to Wi-Fi or turn off airplane mode to update prices.").assertIsDisplayed()
        compose.onNodeWithText("(DNS)", substring = true).assertDoesNotExist()
        for (pair in listOf("BTC", "ETH", "SOL")) {
            compose.onNodeWithText("$pair/USDT · Binance").assertIsDisplayed()
        }
        compose.runOnIdle { connection.value = PriceConnection.OFFLINE }
        compose.onNodeWithText("Airplane mode is on").assertDoesNotExist()
        compose.onNodeWithText("No network connection").assertIsDisplayed()
        compose.runOnIdle { connection.value = PriceConnection.ONLINE }
        compose.onNodeWithText("No network connection").assertDoesNotExist()
        compose.onNodeWithText("Back online").assertIsDisplayed()
        compose.onNodeWithText("(DNS)", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Retry").assertIsEnabled().performClick()
        compose.onNodeWithText("Back online").assertDoesNotExist()
        compose.onNodeWithText("(DNS)", substring = true).assertIsDisplayed()
    }

    @Test fun specificExchangeErrorsAndAgesStayVisibleAlongsideNetworkAdvice() {
        val key = MarketKey("binance:ETH/BTC")
        val connection = mutableStateOf(PriceConnection.SIGN_IN)
        val issues = listOf(
            PriceRefreshIssue(key, PriceIssueKind.ERROR, failure = ExchangeFailureKind.RATE_LIMITED,
                lastPriceReceivedAtEpochMs = System.currentTimeMillis() - 12_000),
            PriceRefreshIssue(MarketKey("binance:SOL/USDT"), PriceIssueKind.UNCONFIRMED),
        )
        compose.setContent {
            TabGreaterTheme {
                PriceStatusSheet(
                    status = PriceRefreshStatus.ERROR, issues = issues, connection = connection.value,
                    refreshInProgress = false, onRetry = {}, onDismiss = {},
                )
            }
        }
        compose.onNodeWithText("Network sign-in required").assertIsDisplayed()
        compose.onNodeWithText("The exchange limited price requests. Try again later.").assertIsDisplayed()
        compose.onNodeWithText("Last price update received", substring = true).assertIsDisplayed()
        compose.onNodeWithText("SOL/USDT · Binance").assertIsDisplayed()
        compose.runOnIdle { connection.value = PriceConnection.ONLINE }
        compose.onNodeWithText("Back online").assertDoesNotExist()
        compose.onNodeWithText("The exchange limited price requests. Try again later.").assertIsDisplayed()
    }

    @Test fun offlineAdviceDoesNotOverrideEmptyOrUnresolvableLists() {
        val status = mutableStateOf(PriceRefreshStatus.EMPTY)
        compose.setContent {
            TabGreaterTheme {
                PriceStatusSheet(
                    status = status.value, issues = emptyList(), connection = PriceConnection.AIRPLANE,
                    refreshInProgress = false, onRetry = {}, onDismiss = {},
                )
            }
        }
        compose.onNodeWithText("No prices to check").assertIsDisplayed()
        compose.onNodeWithText("Airplane mode is on").assertDoesNotExist()
        compose.runOnIdle { status.value = PriceRefreshStatus.UNAVAILABLE }
        compose.onNodeWithText("Saved pairs unavailable").assertIsDisplayed()
        compose.onNodeWithText("Airplane mode is on").assertDoesNotExist()
        compose.onNodeWithText("Retry").assertDoesNotExist()
    }

    @Test fun noRetryPromptWhileTheFirstPriceRequestIsInFlight() {
        val status = mutableStateOf(PriceRefreshStatus.REFRESHING)
        compose.setContent {
            TabGreaterTheme {
                PriceStatusSheet(
                    status = status.value,
                    issues = listOf(PriceRefreshIssue(MarketKey("binance:BTC/USDT"), PriceIssueKind.UNCONFIRMED)),
                    refreshInProgress = status.value == PriceRefreshStatus.REFRESHING,
                    onRetry = {}, onDismiss = {},
                )
            }
        }
        compose.onNodeWithText("Waiting for the first price update.").assertIsDisplayed()
        compose.onNodeWithText("Retry").assertDoesNotExist()
        compose.runOnIdle { status.value = PriceRefreshStatus.STALE }
        compose.onNodeWithText("Retry").assertIsEnabled()
    }

    @Test fun detailsScrollAtLargeFontAndRetryCannotBeDuplicatedWhileRunning() {
        val running = mutableStateOf(true)
        var retries = 0
        val issues = (1..20).map {
            PriceRefreshIssue(MarketKey("binance:PAIR$it/USDT"), PriceIssueKind.ERROR)
        }
        compose.setContent {
            val density = LocalDensity.current.density
            CompositionLocalProvider(LocalDensity provides Density(density, fontScale = 2f)) {
                TabGreaterTheme {
                    PriceStatusSheet(
                        status = PriceRefreshStatus.ERROR,
                        issues = issues,
                        refreshInProgress = running.value,
                        onRetry = { retries++ },
                        onDismiss = {},
                    )
                }
            }
        }
        compose.onNodeWithText("Retry").assertIsNotEnabled()
        compose.onNodeWithText("PAIR20/USDT · Binance").performScrollTo().assertIsDisplayed()
        compose.runOnIdle { running.value = false }
        compose.onNodeWithText("Retry").assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(1, retries) }
    }
}
