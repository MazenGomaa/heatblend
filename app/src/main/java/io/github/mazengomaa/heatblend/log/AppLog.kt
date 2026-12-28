package io.github.mazengomaa.heatblend.log

/** Structured, append-only event log. Implementations must be thread-safe. */
interface AppLog {
    fun event(name: String, fields: Map<String, Any?> = emptyMap())
}

object NoopLog : AppLog {
    override fun event(name: String, fields: Map<String, Any?>) = Unit
}
