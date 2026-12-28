package io.github.mazengomaa.heatblend.ui

import android.app.Application
import android.content.ComponentName
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.core.app.ApplicationProvider
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** N1: the menu bar's tabs say they are tabs, and which one is open; the close pill stays a button. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h806dp-port-xxhdpi")
class MenuBarSemanticsTest {
    private val compose = createComposeRule()

    /** Robolectric knows no ComponentActivity (the test manifest is not merged into unit tests): register it first. */
    @get:Rule val rules: RuleChain = RuleChain.outerRule(object : ExternalResource() {
        override fun before() {
            val app = ApplicationProvider.getApplicationContext<Application>()
            shadowOf(app.packageManager).addActivityIfNotPresent(ComponentName(app, ComponentActivity::class.java))
        }
    }).around(compose)

    private val isTab = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)

    @Test
    fun openTabIsSelectedTab() {
        val tabs = listOf(Tool("Spot", true, selected = true), Tool("Line", true), Tool("Area", true))
        compose.setContent { MenuBarView(MenuBar("Measure", ToolIcons.Back, "Close Measure", {}, tabs)) }
        compose.onNodeWithTag(TOOL_TAG + "Spot").assert(isTab).assertIsSelected()
        compose.onNodeWithTag(TOOL_TAG + "Line").assert(isTab).assertIsNotSelected()
        compose.onNodeWithTag(TOOL_TAG + "Area").assert(isTab).assertIsNotSelected()
        compose.onNodeWithTag(MENU_BACK_TAG).assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
    }
}
