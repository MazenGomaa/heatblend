package io.github.mazengomaa.heatblend.blend

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PhoneCamChoiceTest {
    @Test fun fpsPrefersExactly25() =
        assertEquals(25 to 25, choosePhoneFps(listOf(15 to 30, 24 to 30, 25 to 25, 30 to 30)))

    @Test fun fpsThen24To30() = assertEquals(24 to 30, choosePhoneFps(listOf(15 to 30, 24 to 30, 30 to 30)))

    @Test fun fpsThenTheNarrowestRangeHolding25() =
        assertEquals(20 to 30, choosePhoneFps(listOf(7 to 30, 20 to 30, 30 to 60)))

    @Test fun fpsWithoutAnyRangeHolding25TakesTheClosest() =
        assertEquals(30 to 30, choosePhoneFps(listOf(30 to 30, 60 to 60, 10 to 15)))

    @Test fun fpsNoneOffered() = assertNull(choosePhoneFps(emptyList()))

    @Test fun sizeTakesTheLargest4by3AtMost640Wide() =
        assertEquals(640 to 480, choosePhoneSize(listOf(1920 to 1080, 640 to 480, 320 to 240, 720 to 480, 1280 to 960)))

    @Test fun sizeSmaller4by3WhenNo640() =
        assertEquals(320 to 240, choosePhoneSize(listOf(1920 to 1080, 800 to 600, 320 to 240, 640 to 360)))

    @Test fun sizeAnyAspectAtMost640WhenNo4by3() =
        assertEquals(640 to 360, choosePhoneSize(listOf(1920 to 1080, 640 to 360, 352 to 288)))

    @Test fun sizeSmallestWhenAllAreTooBig() = assertEquals(800 to 600, choosePhoneSize(listOf(1920 to 1080, 800 to 600)))

    @Test fun focusDioptresToMetres() {
        assertEquals(0.5, focusMetres(2f)!!, 1e-6)
        assertEquals(Double.POSITIVE_INFINITY, focusMetres(0f)!!, 0.0)
        assertEquals(0.1, focusMetres(25f)!!, 1e-6) // clamped
        assertNull(focusMetres(null))
    }
}
