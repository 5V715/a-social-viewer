package dev.silas.socialviewer.follow

/**
 * A followed account on one network. [handle] follows the site's conventions (see Sites):
 * "natgeo" (Instagram, X, Pinterest, Facebook), "@user" (TikTok, Threads), "r/kotlin" / "u/spez" (Reddit).
 */
data class Account(
    val network: String,
    val handle: String,
    val addedAt: Long,
    val displayName: String? = null,
    val avatarUrl: String? = null,
    val bio: String? = null,
    val followers: Long? = null,
    val postCount: Long? = null,
    val isPrivate: Boolean = false,
    /** Network-specific id needed later (Instagram user id for stories). */
    val networkId: String? = null,
    val lastAttemptAt: Long = 0,
    val lastSuccessAt: Long = 0,
    val lastStatus: String? = null,
    val lastError: FetchError? = null,
    val diagnostics: String? = null,
) {
    val key: String get() = keyOf(network, handle)
    val label: String get() = if (handle.startsWith("@") || handle.contains('/')) handle else "@$handle"

    companion object {
        fun keyOf(network: String, handle: String) = "$network:${handle.lowercase()}"
    }
}

data class Post(
    val network: String,
    val handle: String,
    /** Unique within the network. */
    val id: String,
    val url: String,
    /** Epoch ms, null if unknown. */
    val takenAt: Long?,
    val thumbUrl: String?,
    val text: String?,
    val isVideo: Boolean = false,
    val isCarousel: Boolean = false,
    /** When the app first saw it; orders posts without [takenAt]. */
    val firstSeen: Long,
    /** NEW until opened, or until the account is opened. */
    val isNew: Boolean = false,
) {
    val accountKey: String get() = Account.keyOf(network, handle)
    val sortTime: Long get() = takenAt ?: firstSeen
}

enum class FetchError {
    LOGIN_REQUIRED,
    RATE_LIMITED,
    NOT_FOUND,
    NETWORK,
    UNREADABLE,
}

/** What a source read for an account. */
data class Profile(
    val displayName: String? = null,
    val avatarUrl: String? = null,
    val bio: String? = null,
    val followers: Long? = null,
    val postCount: Long? = null,
    val isPrivate: Boolean = false,
    val networkId: String? = null,
    val posts: List<PostData> = emptyList(),
)

data class PostData(
    val id: String,
    val url: String,
    val takenAt: Long?,
    val thumbUrl: String?,
    val text: String?,
    val isVideo: Boolean = false,
    val isCarousel: Boolean = false,
)

sealed class FetchResult {
    /** [via] names the method that worked, e.g. "profile JSON (in page)". */
    data class Ok(val profile: Profile, val via: String, val diagnostics: String) : FetchResult()
    data class Fail(val error: FetchError, val message: String, val diagnostics: String) : FetchResult()

    companion object {
        fun messageFor(e: FetchError) = when (e) {
            FetchError.LOGIN_REQUIRED -> "The site wants a login for this right now"
            FetchError.RATE_LIMITED -> "Rate limit – try again later"
            FetchError.NOT_FOUND -> "Account not found"
            FetchError.NETWORK -> "No connection"
            FetchError.UNREADABLE -> "Couldn't read the site's answer"
        }
    }
}

/** Last story check of an Instagram account (via the viewer site), and which items were already seen. */
data class StoryState(
    val items: List<StoryMedia> = emptyList(),
    val checkedAt: Long = 0,
    val status: StoryCheck.Status? = null,
    val seenKeys: Set<String> = emptySet(),
    val diagnostics: String? = null,
) {
    val newCount: Int get() = items.count { it.key !in seenKeys }
    val hasNew: Boolean get() = newCount > 0
}
