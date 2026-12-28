package io.github.mazengomaa.heatblend.sim

import java.io.File
import java.util.Locale

/** One test step's checks and numbers: written to <dir>/<step>.md; [finish] fails the test if any check failed. */
class StepReport(private val step: String, private val title: String, private val dir: File = File("build/a2b-sim")) {
    private val lines = ArrayList<String>()
    private val failed = ArrayList<String>()

    fun check(what: String, ok: Boolean, detail: String = "") {
        lines += "- ${if (ok) "PASS" else "FAIL"} $what" + if (detail.isNotEmpty()) ": $detail" else ""
        if (!ok) failed += "$what $detail"
    }

    fun note(text: String) { lines += "- $text" }

    fun finish() {
        val f = File(dir, "$step.md")
        f.parentFile.mkdirs()
        f.writeText("## $step: $title\n" + lines.joinToString("\n") + "\n")
        if (failed.isNotEmpty()) throw AssertionError("$step:\n  " + failed.joinToString("\n  "))
    }
}

fun f1(v: Double) = String.format(Locale.US, "%.1f", v)
fun f2(v: Double) = String.format(Locale.US, "%.2f", v)

/** The number in a reading text ("40.1 C", "−3.0 C", ">185 C" gives NaN). */
fun num(text: String?): Double =
    text?.replace('−', '-')?.let { Regex("-?\\d+(\\.\\d+)?").find(it)?.value?.toDouble() }?.takeIf { !text.startsWith(">") } ?: Double.NaN
