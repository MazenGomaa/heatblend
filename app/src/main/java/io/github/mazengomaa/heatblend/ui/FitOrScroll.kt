package io.github.mazengomaa.heatblend.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Constraints
import kotlinx.coroutines.channels.Channel

/**
 * Shows the first of [variants] (most roomy first) whose height fits the space this gets, measured on the phone
 * itself, so it adapts to any screen, display size and font size. If none fits, the last variant scrolls.
 *
 * Each try is measured in a hidden copy (no semantics, never placed), so taps and TalkBack only ever reach the one
 * shown; that one is composed in its own slot.
 *
 * [onChoice] (optional) hears the index of the variant shown (the last one when it scrolls), during layout, so something
 * elsewhere can match it; it must not change the space this one gets, or the choice could flip back and forth.
 *
 * [stableKey] (optional) is for a panel whose content changes many times a second (the live readings):
 * it returns everything that can change which variant fits (which rows show, not their values). While it, the space,
 * the density, the font size and the number of variants stay the same, the choice is kept and the tries are skipped,
 * so only the copy shown stays composed and updates. The kept choice is still checked on every pass: if its content
 * has grown past the space after all, the tries run again. It is read as state, so a new key measures again.
 * Null: every pass tries the variants, as before.
 */
@Composable
fun FitOrScroll(
    modifier: Modifier = Modifier, variants: List<@Composable () -> Unit>, onChoice: ((Int) -> Unit)? = null,
    stableKey: (() -> Any?)? = null,
) {
    val scroll = rememberScrollState()
    val keyFn by rememberUpdatedState(stableKey)
    val key = remember { derivedStateOf { keyFn?.invoke() } }
    val kept = remember { KeptChoice() }
    // Bumped after a pass that ran the tries (keyed only): the hidden copies live until the next measure pass, and
    // with fixed-height content none may come, so this asks for one; that pass takes the kept choice and drops them.
    // Asked for through a channel and done in the next frame, since a state written inside the measure pass that reads
    // it starts no new pass.
    var settle by remember { mutableIntStateOf(0) }
    val settleAsk = remember { Channel<Unit>(Channel.CONFLATED) }
    if (stableKey != null) LaunchedEffect(settleAsk) { for (ask in settleAsk) { withFrameNanos { }; settle++ } }
    SubcomposeLayout(modifier) { c ->
        if (stableKey != null) settle // read: a bump measures again
        val loose = c.copy(minHeight = 0, maxHeight = Constraints.Infinity)
        val keyed = stableKey != null
        val now = if (keyed) listOf(c, density, fontScale, variants.size, key.value) else null
        var tooTall = -1 // the kept variant, when it no longer fits
        if (keyed && kept.forWhat == now) {
            val i = kept.index
            if (i < 0) {
                onChoice?.invoke(variants.lastIndex)
                val shown = subcompose("show-1") { Box(Modifier.testTag(SCROLL_FALLBACK_TAG).verticalScroll(scroll)) { variants.last()() } }
                    .map { it.measure(c.copy(minHeight = 0)) }
                val w = (shown.maxOfOrNull { it.width } ?: 0).coerceIn(c.minWidth, c.maxWidth)
                val h = (shown.maxOfOrNull { it.height } ?: 0).coerceIn(c.minHeight, c.maxHeight)
                return@SubcomposeLayout layout(w, h) { shown.forEach { it.place(0, 0) } }
            }
            // Measured without a height limit, like a try: content that fits measures the same either way, and content
            // that does not shows it here.
            val shown = subcompose("show$i") { variants[i]() }.map { it.measure(loose) }
            if (!c.hasBoundedHeight || (shown.maxOfOrNull { it.height } ?: 0) <= c.maxHeight) {
                onChoice?.invoke(i)
                val w = (shown.maxOfOrNull { it.width } ?: 0).coerceIn(c.minWidth, c.maxWidth)
                val h = (shown.maxOfOrNull { it.height } ?: 0).coerceIn(c.minHeight, c.maxHeight)
                return@SubcomposeLayout layout(w, h) { shown.forEach { it.place(0, 0) } }
            }
            tooTall = i
        }
        var chosen = -1
        for ((i, v) in variants.withIndex()) {
            if (i == tooTall) continue // just measured, does not fit (and its shown copy must not be measured twice)
            val trial = subcompose("try$i") { Box(Modifier.clearAndSetSemantics { }) { v() } }.map { it.measure(loose) }
            if (!c.hasBoundedHeight || (trial.maxOfOrNull { it.height } ?: 0) <= c.maxHeight) {
                chosen = i
                break
            }
        }
        if (keyed) { kept.forWhat = now; kept.index = chosen; settleAsk.trySend(Unit) }
        onChoice?.invoke(if (chosen >= 0) chosen else variants.lastIndex)
        val shown = subcompose("show$chosen") {
            if (chosen >= 0) variants[chosen]() else Box(Modifier.testTag(SCROLL_FALLBACK_TAG).verticalScroll(scroll)) { variants.last()() }
        }.map { it.measure(c.copy(minHeight = 0)) }
        val w = (shown.maxOfOrNull { it.width } ?: 0).coerceIn(c.minWidth, c.maxWidth)
        val h = (shown.maxOfOrNull { it.height } ?: 0).coerceIn(c.minHeight, c.maxHeight)
        layout(w, h) { shown.forEach { it.place(0, 0) } }
    }
}

/** The variant a keyed [FitOrScroll] chose last and what it chose it for. Not state: read and written in layout only. */
private class KeptChoice {
    var forWhat: List<Any?>? = null
    var index = -1
}

/** Marks a [FitOrScroll] that had to scroll (nothing fitted), so the screenshot test can tell. */
const val SCROLL_FALLBACK_TAG = "fitOrScroll.scrolls"
