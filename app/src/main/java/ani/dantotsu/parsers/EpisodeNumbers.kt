package ani.dantotsu.parsers

/**
 * Episode numbers arrive as floats from the extension runtimes, which stringifies them as
 * "1.0", "2.0" and so on. The UI (and the saved progress keys) read better as "1", "2", so a
 * whole number drops its decimal tail while real half episodes such as "1.5" are kept.
 */
fun String.cleanEpisodeNumber(): String {
    val value = toFloatOrNull() ?: return this
    return if (value == value.toLong().toFloat()) value.toLong().toString() else this
}
