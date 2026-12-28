package io.github.mazengomaa.heatblend.ui

import android.app.Application
import android.content.ComponentName
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The shared controls of panel layout 3c: what they say (role, state), and that they fit and line up. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h806dp-port-xxhdpi")
class PanelControlsTest {
    private val compose = createComposeRule()

    /** Robolectric knows no ComponentActivity (the test manifest is not merged into unit tests): register it first. */
    @get:Rule val rules: RuleChain = RuleChain.outerRule(object : ExternalResource() {
        override fun before() {
            val app = ApplicationProvider.getApplicationContext<Application>()
            shadowOf(app.packageManager).addActivityIfNotPresent(ComponentName(app, ComponentActivity::class.java))
        }
    }).around(compose)

    private fun show(fontScale: Float = 1f, content: @Composable () -> Unit) = compose.setContent {
        CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
            MaterialTheme(colorScheme = ThermColors) { Box(Modifier.width(360.dp)) { content() } }
        }
    }

    private fun role(r: Role) = SemanticsMatcher.expectValue(SemanticsProperties.Role, r)
    private val abc = listOf("A", "B", "C")

    @Test
    fun aJoinedBarIsRadioButtonsAndSaysWhichIsOn() {
        var picked: String? = null
        show { JoinedBar(abc, { it }, { it == "B" }) { picked = it } }
        compose.onNodeWithText("B").assert(role(Role.RadioButton)).assertIsSelected()
        compose.onNodeWithText("A").assert(role(Role.RadioButton)).assertIsNotSelected()
        compose.onNodeWithText("C").assert(role(Role.RadioButton)).assertIsNotSelected().performClick()
        assertEquals("C", picked)
    }

    @Test
    fun aMultiChoiceBarIsCheckboxes() {
        show { JoinedBar(abc, { it }, { it != "B" }, single = false) {} }
        compose.onNodeWithText("A").assert(role(Role.Checkbox)).assertIsOn()
        compose.onNodeWithText("B").assert(role(Role.Checkbox)).assertIsOff()
        compose.onNodeWithText("C").assert(role(Role.Checkbox)).assertIsOn()
    }

    @Test
    fun aDisabledBarTakesNoTap() {
        var picked: String? = null
        show { JoinedBar(abc, { it }, { it == "B" }, enabled = false) { picked = it } }
        for (o in abc) compose.onNodeWithText(o).assertIsNotEnabled().performClick()
        assertNull(picked)
    }

    @Test
    fun segmentsAreEqualAndUncutAt360dpAndFont2() {
        val names = listOf("Auto", "Normal", "High", "Rainbow", "Centre")
        show(fontScale = 2f) { JoinedBar(names, { it }, { it == "Auto" }) {} }
        val widths = names.map { n -> compose.onNodeWithText(n).getBoundsInRoot().let { (it.right - it.left).value } }
        assertTrue("equal segments: $widths", widths.max() - widths.min() <= 1f / compose.density.density + 0.01f)
        for (n in names) {
            val r = mutableListOf<TextLayoutResult>()
            compose.onNodeWithText(n, useUnmergedTree = true).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(r)
            assertFalse("$n not cut", r.single().hasVisualOverflow)
        }
    }

    @Test
    fun aStackedRowPutsTheLabelAbove() {
        show { PanelRow("Every", stacked = true) { PillButton("Start") {} } }
        val label = compose.onNodeWithText("Every").getBoundsInRoot()
        val control = compose.onNodeWithText("Start").getBoundsInRoot()
        assertTrue("$label above $control", label.bottom <= control.top)
    }

    @Test
    fun aRowPutsTheLabelLeftOnTheSameLine() {
        show { PanelRow("Every") { PillButton("Start") {} } }
        val label = compose.onNodeWithText("Every").getBoundsInRoot()
        val control = compose.onNodeWithText("Start").getBoundsInRoot()
        assertTrue("$label left of $control", label.right <= control.left)
        assertEquals((label.top + label.bottom).value / 2, (control.top + control.bottom).value / 2, 1f)
        assertEquals("the control ends at the right edge", 360f, control.right.value, 0.5f)
    }
}
