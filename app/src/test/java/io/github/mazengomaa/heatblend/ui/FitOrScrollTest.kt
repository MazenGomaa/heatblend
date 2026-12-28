package io.github.mazengomaa.heatblend.ui

import android.app.Application
import android.content.ComponentName
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * With a stable key, FitOrScroll keeps its choice, so a value change composes only the copy shown; a new
 * key (or content that outgrew the space) tries the variants again.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FitOrScrollTest {
    private val compose = createComposeRule()

    @get:Rule val rules: RuleChain = RuleChain.outerRule(object : ExternalResource() {
        override fun before() {
            val app = ApplicationProvider.getApplicationContext<Application>()
            shadowOf(app.packageManager).addActivityIfNotPresent(ComponentName(app, ComponentActivity::class.java))
        }
    }).around(compose)

    private var value by mutableIntStateOf(0)  // a reading: changes often, never the height
    private var rows by mutableIntStateOf(2)   // in the key: changes the height
    private var extra by mutableIntStateOf(0)  // not in the key, but changes the height of the roomy variant
    private val composed = IntArray(2)         // how often each variant's leaf was composed
    private var choice = -1

    @Composable
    private fun Leaf(variant: Int, rowDp: Int) {
        composed[variant]++
        Box(Modifier.width(100.dp).height((rows * rowDp + extra).dp)) { Text("$value") }
    }

    /** A 100 dp high space; the roomy variant has 40 dp rows, the compact one 20 dp rows. */
    private fun show(keyed: Boolean) {
        compose.setContent {
            Box(Modifier.width(100.dp).height(100.dp)) {
                FitOrScroll(
                    variants = listOf({ Leaf(0, 40) }, { Leaf(1, 20) }), onChoice = { choice = it },
                    stableKey = if (keyed) ({ rows }) else null,
                )
            }
        }
        compose.waitForIdle()
    }

    private fun change(f: () -> Unit) {
        composed.fill(0)
        f()
        compose.waitForIdle()
    }

    @Test fun withoutAKeyAValueChangeComposesTheTryAndTheShownCopy() {
        show(keyed = false)
        assertEquals(0, choice)
        change { value = 1 }
        assertEquals(2, composed[0])
        assertEquals(0, composed[1])
    }

    @Test fun withAKeyAValueChangeComposesOnlyTheShownCopy() {
        show(keyed = true)
        assertEquals(0, choice)
        change { value = 1 }
        change { value = 2 } // the try made by the first pass is gone by now
        assertEquals(1, composed[0])
        assertEquals(0, composed[1])
        assertEquals(0, choice)
    }

    @Test fun aNewKeyTriesAgainAndCanChangeTheChoice() {
        show(keyed = true)
        change { rows = 3 } // 120 dp does not fit, 60 dp does
        assertEquals(1, choice)
        change { value = 5 }
        change { value = 6 }
        assertEquals(0, composed[0])
        assertEquals(1, composed[1])
        change { rows = 2 }
        assertEquals(0, choice)
    }

    @Test fun contentThatOutgrowsTheSpaceUnderTheSameKeyIsCaught() {
        show(keyed = true)
        assertEquals(0, choice)
        change { extra = 30 } // roomy: 110 dp, compact: 70 dp
        assertEquals(1, choice)
        change { extra = 70 } // roomy: 150 dp, compact: 110 dp: nothing fits, the last one scrolls
        assertEquals(1, choice)
        compose.onNodeWithTagOrNull(SCROLL_FALLBACK_TAG)
    }

    private fun androidx.compose.ui.test.junit4.ComposeContentTestRule.onNodeWithTagOrNull(tag: String) =
        onNode(androidx.compose.ui.test.hasTestTag(tag)).assertExists()
}
