package dev.silas.socialviewer

/** A locally followed account. [handle] is site-specific: "natgeo", "@user", "r/kotlin". */
data class Follow(val site: String, val handle: String) {
    val siteOrNull: Site? get() = Sites.byName(site)
    val profileUrl: String? get() = siteOrNull?.profileUrl?.invoke(handle)
    val storyUrl: String? get() = siteOrNull?.storyUrl?.invoke(handle)
    val label: String get() = if (handle.startsWith("@") || handle.contains('/')) handle else "@$handle"
}

/**
 * Tiny JSON codec for the follow list: `[{"site":"Instagram","handle":"natgeo"}, …]`.
 * Hand-rolled because org.json is stubbed in JVM unit tests; handles never contain quotes.
 */
object FollowCodec {

    fun encode(follows: List<Follow>): String =
        follows.joinToString(",\n  ", prefix = "[\n  ", postfix = "\n]") {
            """{"site":"${esc(it.site)}","handle":"${esc(it.handle)}"}"""
        }

    /** Lenient: ignores unknown keys and whitespace, skips entries for unknown sites. */
    fun decode(json: String): List<Follow> =
        Regex("""\{[^{}]*\}""").findAll(json).mapNotNull { obj ->
            val site = field(obj.value, "site") ?: return@mapNotNull null
            val handle = field(obj.value, "handle")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            Follow(site, handle).takeIf { Sites.byName(site) != null }
        }.distinct().toList()

    private fun field(obj: String, key: String): String? =
        Regex(""""$key"\s*:\s*"((?:[^"\\]|\\.)*)"""").find(obj)?.groupValues?.get(1)
            ?.replace("\\\"", "\"")?.replace("\\\\", "\\")

    private fun esc(s: String) = s.replace("\\", "\\\\").replace("\"", "\\\"")
}
