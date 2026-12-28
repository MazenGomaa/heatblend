package io.github.mazengomaa.heatblend.ui

import android.app.Application
import android.content.ComponentName
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.click
import androidx.compose.ui.geometry.Offset
import io.github.mazengomaa.heatblend.live.ExtrasTab
import io.github.mazengomaa.heatblend.live.MeasureTab
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The tool bar's rules: grouped by kind, every cell the same size, the same gap everywhere, names readable. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp") // the default 470 dp window would cut the rail
class ToolBarTest {
    private val compose = createComposeRule()

    /** Robolectric knows no ComponentActivity (the test manifest is not merged into unit tests): register it first. */
    @get:Rule val rules: RuleChain = RuleChain.outerRule(object : ExternalResource() {
        override fun before() {
            val app = ApplicationProvider.getApplicationContext<Application>()
            shadowOf(app.packageManager).addActivityIfNotPresent(ComponentName(app, ComponentActivity::class.java))
        }
    }).around(compose)

    /** Shaped like `railTools`: the same labels, icons and kinds, without a view model. */
    private val tools = listOf(
        Tool("Palette", true, true, icon = ToolIcons.Palette, kind = ToolKind.Panel),
        Tool("Range", true, icon = ToolIcons.Range, kind = ToolKind.Panel),
        Tool("Blend", true, icon = ToolIcons.Blend, kind = ToolKind.Panel),
        Tool("Measure", true, icon = ToolIcons.Measure, kind = ToolKind.Menu),
        Tool("Extras", true, icon = ToolIcons.Extras, kind = ToolKind.Menu),
        Tool("Gallery", true, icon = ToolIcons.Gallery, kind = ToolKind.Screen),
        Tool("Settings", true, icon = ToolIcons.Settings, kind = ToolKind.Screen),
    )
    private val order = listOf("Palette", "Range", "Blend", "Measure", "Extras", "Gallery", "Settings")

    private fun show(vertical: Boolean, width: Dp, fontScale: Float = 1.5f) {
        compose.setContent {
            val d = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(d.density, fontScale)) {
                androidx.compose.material3.MaterialTheme(colorScheme = ThermColors) {
                    val box = if (vertical) Modifier.width(width).height(800.dp) else Modifier.width(width)
                    Box(box) { ToolBar(tools, vertical, Modifier.let { if (vertical) it.width(width) else it }) }
                }
            }
        }
    }

    private fun cell(label: String): DpRect = compose.onNodeWithTag(TOOL_TAG + label).getBoundsInRoot()
    private fun bar(): DpRect = compose.onNodeWithTag(TOOL_BAR_TAG).getBoundsInRoot()

    @Test
    fun barIsGroupedByKind() {
        show(vertical = false, width = 360.dp)
        val lefts = order.map { cell(it).left.value }
        assertEquals("cells in the order Panel / Menu / Screen", lefts.sorted(), lefts)
        assertEquals(order, tools.sortedBy { it.kind.ordinal }.map { it.label })
    }

    private fun assertEqualAndEquallySpaced(vertical: Boolean) {
        val px = 1f / compose.density.density + 0.01f // 1 px in dp
        val cells = order.map { cell(it) }
        val outer = bar()
        val sizes = cells.map { if (vertical) (it.bottom - it.top).value else (it.right - it.left).value }
        assertTrue("equal cells: $sizes", sizes.max() - sizes.min() <= px)
        val gaps = cells.zipWithNext { a, b -> if (vertical) (b.top - a.bottom).value else (b.left - a.right).value }
        assertTrue("no overlap: $gaps", gaps.all { it >= -0.01f })
        assertTrue("equal gaps: $gaps", gaps.max() - gaps.min() <= px)
        cells.forEach { c ->
            assertTrue("inside the bar: $c in $outer", c.left >= outer.left - 0.01.dp && c.right <= outer.right + 0.01.dp &&
                c.top >= outer.top - 0.01.dp && c.bottom <= outer.bottom + 0.01.dp)
        }
    }

    @Test
    fun cellsAreEqualAndEquallySpaced() {
        show(vertical = false, width = 360.dp)
        assertEqualAndEquallySpaced(vertical = false)
    }

    @Test
    fun railCellsAreEqualAndEquallySpaced() {
        show(vertical = true, width = 84.dp)
        assertEqualAndEquallySpaced(vertical = true)
    }

    @Test
    fun namesStayReadable() {
        show(vertical = false, width = 360.dp)
        order.forEach { label ->
            val node = compose.onNodeWithText(label, useUnmergedTree = true)
            node.assertExists()
            val t = node.getBoundsInRoot()
            val c = cell(label)
            assertTrue("$label text inside its cell: $t in $c", t.left >= c.left - 0.01.dp && t.right <= c.right + 0.01.dp)
            val layouts = mutableListOf<TextLayoutResult>()
            node.fetchSemanticsNode().config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(layouts)
            val r = layouts.single()
            assertEquals("$label on one line", 1, r.lineCount)
            assertFalse("$label not cut", r.hasVisualOverflow)
            assertTrue("$label not empty", r.size.width > 0)
        }
    }

    /** The open panel's cell is the way back to the readings, and says so. */
    @Test
    fun openPanelCellIsTheWayBack() {
        show(vertical = false, width = 360.dp) // Palette is the selected tool in [tools]
        val palette = compose.onNodeWithTag(TOOL_TAG + "Palette").fetchSemanticsNode().config
        assertEquals(listOf("Close Palette, back to the readings"), palette.getOrNull(SemanticsProperties.ContentDescription))
        val range = compose.onNodeWithTag(TOOL_TAG + "Range").fetchSemanticsNode().config
        assertEquals(null, range.getOrNull(SemanticsProperties.ContentDescription))
    }

    // The menu bar (Measure / Extras open, portrait).

    private fun showMenu(bar: MenuBar, width: Dp = 360.dp, fontScale: Float = 1.5f) {
        compose.setContent {
            val d = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(d.density, fontScale)) {
                androidx.compose.material3.MaterialTheme(colorScheme = ThermColors) {
                    Box(Modifier.width(width)) { MenuBarView(bar) }
                }
            }
        }
    }

    private fun lefts(labels: List<String>) = labels.map { cell(it).left.value }

    @Test
    fun measureBarHasItsTabsThenBack() {
        var closed = 0
        var picked: MeasureTab? = null
        showMenu(measureBar(MeasureTab.Tools, onClose = { closed++ }, onTab = { picked = it }))
        val back = compose.onNodeWithTag(MENU_BACK_TAG)
        assertEquals("Close Measure", back.fetchSemanticsNode().config.getOrNull(SemanticsProperties.ContentDescription)?.single())
        val tabs = listOf("Tools", "Δ, line", "Markers", "Alarms", "Flatten")
        val xs = lefts(tabs)
        assertEquals("tabs in order", xs.sorted(), xs)
        assertTrue("back after the tabs, bottom right", back.getBoundsInRoot().left.value >= cell(tabs.last()).right.value - 0.01f)
        back.performClick()
        assertEquals(1, closed)
        compose.onNodeWithTag(TOOL_TAG + "Alarms").performClick()
        assertEquals(MeasureTab.Alarms, picked)
    }

    @Test
    fun menuTabsAreEqualAndDoNotOverlap() {
        showMenu(measureBar(MeasureTab.Delta, onClose = {}, onTab = {}))
        val px = 1f / compose.density.density + 0.01f
        val tabs = listOf("Tools", "Δ, line", "Markers", "Alarms", "Flatten")
        val cells = tabs.map { cell(it) }
        val widths = cells.map { (it.right - it.left).value }
        assertTrue("equal tabs: $widths", widths.max() - widths.min() <= px)
        val gaps = cells.zipWithNext { a, b -> (b.left - a.right).value }
        assertTrue("no overlap: $gaps", gaps.all { it >= -0.01f })
        assertTrue("equal gaps: $gaps", gaps.max() - gaps.min() <= px)
        val back = compose.onNodeWithTag(MENU_BACK_TAG).getBoundsInRoot()
        assertTrue("back does not overlap the tabs", back.left >= cells.last().right)
        tabs.forEachIndexed { i, label ->
            val node = compose.onNodeWithText(label, useUnmergedTree = true)
            val t = node.getBoundsInRoot()
            assertTrue("$label inside its tab", t.left >= cells[i].left - 0.01.dp && t.right <= cells[i].right + 0.01.dp)
            val layouts = mutableListOf<TextLayoutResult>()
            node.fetchSemanticsNode().config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(layouts)
            assertEquals("$label on one line", 1, layouts.single().lineCount)
            assertFalse("$label not cut", layouts.single().hasVisualOverflow)
        }
    }

    /**
     * The drawn tabs and pills stay small, but each one takes taps over the
     * bar's whole height (Compose then widens anything under 48 dp further where nothing else is hit), and a tap on
     * the band just above or below a tab picks that tab.
     */
    @Test
    fun menuTapAreasFillTheBand() {
        var picked: MeasureTab? = null
        var closed = 0
        showMenu(measureBar(MeasureTab.Tools, onClose = { closed++ }, onTab = { picked = it }), fontScale = 1.0f)
        val band = compose.onNodeWithTag(MENU_BAR_TAG).getBoundsInRoot()
        val targets = listOf("Tools", "Δ, line", "Markers", "Alarms", "Flatten").map { cell(it) } +
            compose.onNodeWithTag(MENU_BACK_TAG).getBoundsInRoot()
        targets.forEach { t ->
            assertEquals("tap area reaches the band's top: $t in $band", band.top.value, t.top.value, 0.01f)
            assertEquals("tap area reaches the band's bottom: $t in $band", band.bottom.value, t.bottom.value, 0.01f)
        }
        val markers = cell("Markers")
        val x = (markers.left + markers.right) / 2
        compose.onNodeWithTag(MENU_BAR_TAG).performTouchInput { click(Offset(x.toPx() - band.left.toPx(), 1.dp.toPx())) }
        assertEquals("a tap on the band above Markers picks it", MeasureTab.Markers, picked)
        compose.onNodeWithTag(MENU_BAR_TAG).performTouchInput { click(Offset(x.toPx() - band.left.toPx(), height - 1.dp.toPx())) }
        assertEquals(MeasureTab.Markers, picked)
        val back = compose.onNodeWithTag(MENU_BACK_TAG).getBoundsInRoot()
        compose.onNodeWithTag(MENU_BAR_TAG).performTouchInput {
            click(Offset(((back.left + back.right) / 2 - band.left).toPx(), 1.dp.toPx()))
        }
        assertEquals("a tap on the band above Back closes", 1, closed)
    }

    @Test
    fun toolTapAreasFillTheBar() {
        show(vertical = false, width = 360.dp, fontScale = 1.0f)
        val outer = bar()
        order.forEach {
            val c = cell(it)
            assertEquals("$it reaches the bar's top: $c in $outer", outer.top.value, c.top.value, 0.01f)
            assertEquals("$it reaches the bar's bottom: $c in $outer", outer.bottom.value, c.bottom.value, 0.01f)
        }
    }

    @Test
    fun extrasBarHasLogDifferenceFocusThenBack() {
        var closed = 0
        var picked: ExtrasTab? = null
        showMenu(extrasBar(ExtrasTab.Log, onClose = { closed++ }, onTab = { picked = it }))
        val back = compose.onNodeWithTag(MENU_BACK_TAG)
        assertEquals("Close Extras", back.fetchSemanticsNode().config.getOrNull(SemanticsProperties.ContentDescription)?.single())
        val xs = lefts(listOf("Log", "Difference", "Focus"))
        assertEquals(xs.sorted(), xs)
        assertTrue(back.getBoundsInRoot().left.value >= cell("Focus").right.value - 0.01f)
        back.performClick()
        assertEquals(1, closed)
        compose.onNodeWithTag(TOOL_TAG + "Difference").performClick()
        assertEquals(ExtrasTab.Difference, picked)
    }

    /** Layout 3c: opening a menu swaps the bar in place, so both are equally tall and nothing above them moves. */
    private fun assertMenuBarsAsTallAsTheMainBar(fontScale: Float) {
        compose.setContent {
            val d = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(d.density, fontScale)) {
                androidx.compose.material3.MaterialTheme(colorScheme = ThermColors) {
                    Column(Modifier.width(360.dp)) {
                        ToolBar(tools, vertical = false)
                        Box(Modifier.testTag("measure")) { MenuBarView(measureBar(MeasureTab.Tools, {}, {})) }
                        Box(Modifier.testTag("extras")) { MenuBarView(extrasBar(ExtrasTab.Log, {}, {})) }
                    }
                }
            }
        }
        val px = 1f / compose.density.density + 0.01f
        val main = bar().let { (it.bottom - it.top).value }
        for (tag in listOf("measure", "extras")) {
            val h = compose.onNodeWithTag(tag).getBoundsInRoot().let { (it.bottom - it.top).value }
            assertEquals("$tag bar as tall as the main bar", main, h, px)
        }
    }

    @Test
    fun theMenuBarIsAsTallAsTheMainBar() = assertMenuBarsAsTallAsTheMainBar(1.0f)

    @Test
    fun theMenuBarIsAsTallAsTheMainBarAtALargeFont() = assertMenuBarsAsTallAsTheMainBar(1.5f)

    private fun assertBackSays(name: String, bar: MenuBar) {
        showMenu(bar)
        val px = 1f / compose.density.density + 0.01f
        compose.onNodeWithTag(MENU_BACK_TAG).assertTextEquals(name)
        val back = compose.onNodeWithTag(MENU_BACK_TAG).getBoundsInRoot()
        val tabs = bar.tabs.map { cell(it.label) }
        assertTrue("Back is the last cell", tabs.all { it.right <= back.left })
        assertEquals("Back is as wide as a tab", (tabs[0].right - tabs[0].left).value, (back.right - back.left).value, px)
    }

    @Test
    fun backSaysTheMenusName() = assertBackSays("Measure", measureBar(MeasureTab.Tools, {}, {}))

    @Test
    fun backSaysExtras() = assertBackSays("Extras", extrasBar(ExtrasTab.Log, {}, {}))
}
