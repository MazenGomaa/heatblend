package io.github.mazengomaa.heatblend.capture

/**
 * A [FileCaptureStore] whose [saveText] renames a name saved before, as MediaStore does: the 2nd `x.csv` becomes
 * `x (1).csv`, the 3rd `x (2).csv`.
 */
class RenamingCaptureStore(private val inner: FileCaptureStore) : CaptureStore by inner {
    private val saves = HashMap<String, Int>()

    @Synchronized
    override fun saveText(name: String, mime: String, text: String): SavedText {
        val n = saves.merge(name, 1, Int::plus)!!
        val actual = if (n == 1) name else name.substringBeforeLast('.') + " (${n - 1})." + name.substringAfterLast('.')
        return inner.saveText(actual, mime, text)
    }
}
