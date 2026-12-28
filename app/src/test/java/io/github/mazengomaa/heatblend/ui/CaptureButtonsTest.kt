package io.github.mazengomaa.heatblend.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.robolectric.Shadows.shadowOf
import android.app.Application
import android.content.ComponentName
import androidx.activity.ComponentActivity
import androidx.test.core.app.ApplicationProvider
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A second tap where Video was must hit Stop, not Photo (the row used to recentre when the switches hid). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CaptureButtonsTest {
    private val compose = createComposeRule()

    /** Robolectric knows no ComponentActivity (the test manifest is not merged into unit tests): register it first. */
    @get:Rule val rules: RuleChain = RuleChain.outerRule(object : ExternalResource() {
        override fun before() {
            val app = ApplicationProvider.getApplicationContext<Application>()
            shadowOf(app.packageManager).addActivityIfNotPresent(ComponentName(app, ComponentActivity::class.java))
        }
    }).around(compose)

    private var recording by mutableStateOf(false)
    private var mic by mutableStateOf(false)
    private var micSet = 0

    private fun show(rawShown: Boolean) {
        compose.setContent {
            Row(Modifier.width(360.dp), horizontalArrangement = Arrangement.Center) {
                CaptureButtons({}, RecordControls(recording, raw = false, mic = mic, rawShown = rawShown,
                    onVideo = { recording = !recording }, onRaw = {}, onMic = { micSet++; mic = it }), switches = true)
            }
        }
    }

    private fun stopStaysWhereVideoWas(rawShown: Boolean) {
        show(rawShown)
        val video = compose.onNodeWithContentDescription("Video").getBoundsInRoot()
        val photo = compose.onNodeWithContentDescription("Photo").getBoundsInRoot()
        compose.runOnIdle { recording = true }
        val stop = compose.onNodeWithContentDescription("Stop recording").getBoundsInRoot()
        val photoNow = compose.onNodeWithContentDescription("Photo").getBoundsInRoot()
        assertEquals(video, stop)
        assertEquals(photo, photoNow)
    }

    @Test fun stopIsWhereVideoWasWithRawAndMic() = stopStaysWhereVideoWas(rawShown = true)

    @Test fun stopIsWhereVideoWasWithMicOnly() = stopStaysWhereVideoWas(rawShown = false)

    /** G3: "✓ Mic" was wider than "Mic", so ticking it recentred the row (or wrapped it) and moved Video. */
    @Test fun tickingMicMovesNothing() {
        show(rawShown = true)
        val video = compose.onNodeWithContentDescription("Video").getBoundsInRoot()
        val micChip = compose.onNodeWithContentDescription("Microphone").getBoundsInRoot()
        compose.runOnIdle { mic = true }
        assertEquals(video, compose.onNodeWithContentDescription("Video").getBoundsInRoot())
        assertEquals(micChip, compose.onNodeWithContentDescription("Microphone").getBoundsInRoot())
    }

    @Test fun hiddenSwitchesAreNeitherAnnouncedNorTappable() {
        recording = true
        show(rawShown = true)
        assertTrue(compose.onAllNodes(hasContentDescription("Microphone")).fetchSemanticsNodes().isEmpty())
        assertTrue(compose.onAllNodes(hasContentDescription("Raw data")).fetchSemanticsNodes().isEmpty())
        assertEquals(0, micSet)
    }

    // Raw and Mic as icon toggles in one capsule with Video.

    private fun assertInCapsule(names: List<String>) {
        val px = 1f / compose.density.density + 0.01f
        val boxes = names.map { compose.onNodeWithContentDescription(it).getBoundsInRoot() }
        val video = boxes.first()
        boxes.drop(1).forEach { b ->
            assertTrue("right of Video: $b", b.left >= video.right)
            val mid = (b.top + b.bottom).value / 2
            val vmid = (video.top + video.bottom).value / 2
            assertTrue("centred on Video: $mid vs $vmid", kotlin.math.abs(mid - vmid) <= px)
        }
        val gaps = boxes.zipWithNext { a, b -> (b.left - a.right).value }
        assertTrue("gaps positive and equal: $gaps", gaps.all { it > 0f } && gaps.max() - gaps.min() <= px)
    }

    @Test fun togglesSitInsideTheVideoCapsule() {
        show(rawShown = true)
        assertInCapsule(listOf("Video", "Raw data", "Microphone"))
    }

    @Test fun micOnlyCapsuleKeepsEqualGaps() {
        show(rawShown = false)
        assertInCapsule(listOf("Video", "Microphone"))
        val video = compose.onNodeWithContentDescription("Video").getBoundsInRoot()
        val m = compose.onNodeWithContentDescription("Microphone").getBoundsInRoot()
        assertTrue("one gap", m.left > video.right && m.left - video.right <= 8.dp)
    }

    @Test fun toggleSaysOnOrOff() {
        show(rawShown = true)
        val node = compose.onNodeWithContentDescription("Microphone")
        assertEquals(ToggleableState.Off, node.fetchSemanticsNode().config[SemanticsProperties.ToggleableState])
        node.performClick()
        compose.waitForIdle()
        val after = compose.onNodeWithContentDescription("Microphone").fetchSemanticsNode().config
        assertEquals(ToggleableState.On, after[SemanticsProperties.ToggleableState])
        assertEquals(listOf("Microphone"), after[SemanticsProperties.ContentDescription])
    }
}
