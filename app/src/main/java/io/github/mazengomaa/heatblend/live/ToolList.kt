package io.github.mazengomaa.heatblend.live

import io.github.mazengomaa.heatblend.core.MeasureTool
import io.github.mazengomaa.heatblend.core.Shape
import io.github.mazengomaa.heatblend.core.freeToolId
import io.github.mazengomaa.heatblend.core.movedBy
import io.github.mazengomaa.heatblend.core.nextTool

/**
 * The user's measurement tools and the Δ pair, as an immutable value (pure, no Android). [CameraRuntime] holds one and
 * replaces it on each edit. [deltaPair] holds the ids of the two tools the Δ row compares (first − second); it is
 * null whenever either tool is gone. [nextId] is the next new tool's id: ids are never reused, so a log column or a pick
 * that follows a removed tool never continues with another one.
 */
data class ToolList(
    val tools: List<MeasureTool> = emptyList(), val deltaPair: Pair<Int, Int>? = null, val nextId: Int = freeToolId(tools),
) {
    /** The list with a new tool for [shape], or null at [io.github.mazengomaa.heatblend.core.MAX_TOOLS]. */
    fun add(shape: Shape): ToolList? = nextTool(tools, shape, nextId)?.let { copy(tools = tools + it, nextId = nextId + 1) }

    /** Moves tool [id] by (dx, dy), kept inside the image ([movedBy]); an unknown id changes nothing. */
    fun move(id: Int, dx: Int, dy: Int): ToolList =
        if (tools.none { it.id == id }) this
        else copy(tools = tools.map { if (it.id == id) it.copy(shape = it.shape.movedBy(dx, dy)) else it })

    fun remove(id: Int): ToolList = copy(
        tools = tools.filter { it.id != id },
        deltaPair = deltaPair?.takeUnless { it.first == id || it.second == id },
    )

    fun clear(): ToolList = ToolList(nextId = nextId)

    /** Sets the Δ pair; null unless both ids are present and differ. */
    fun withDelta(pair: Pair<Int, Int>?): ToolList = copy(
        deltaPair = pair?.takeIf { p -> p.first != p.second && tools.any { it.id == p.first } && tools.any { it.id == p.second } },
    )

    /** The tool kinds in order, for the log ("Spot,Box"). */
    fun kinds(): String = tools.joinToString(",") { it.shape::class.simpleName ?: "?" }
}
