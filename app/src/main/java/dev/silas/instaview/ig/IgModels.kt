package dev.silas.instaview.ig

/** A followed Instagram account and what the last refresh learned about it. */
data class IgAccount(
    /** Lower-case username, the key. */
    val username: String,
    val addedAt: Long,
    val userId: String? = null,
    val fullName: String? = null,
    val avatarUrl: String? = null,
    val bio: String? = null,
    val followers: Long? = null,
    val postCount: Long? = null,
    val isPrivate: Boolean = false,
    /** Last refresh attempt (success or not), and last successful one. */
    val lastAttemptAt: Long = 0,
    val lastSuccessAt: Long = 0,
    /** Human-readable outcome of the last attempt, e.g. "12 posts via profile JSON" or the error. */
    val lastStatus: String? = null,
    val lastError: IgError? = null,
    /** Technical details of the last attempt, for "Copy diagnostics". */
    val diagnostics: String? = null,
)

data class IgPost(
    val shortcode: String,
    val username: String,
    /** Epoch ms; null if unknown. */
    val takenAt: Long?,
    val thumbUrl: String?,
    val caption: String?,
    val isVideo: Boolean = false,
    val isCarousel: Boolean = false,
    /** When the app first saw it; orders posts without [takenAt]. */
    val firstSeen: Long,
    /** Shown as NEW until opened (or the account is opened). */
    val isNew: Boolean = false,
) {
    val url: String get() = "https://www.instagram.com/p/$shortcode/"
    val sortTime: Long get() = takenAt ?: firstSeen
}

data class IgStoryItem(
    val id: String,
    val takenAt: Long?,
    val imageUrl: String?,
    val videoUrl: String?,
)

enum class IgError {
    /** Instagram wants a login for this (or logged-out access is blocked right now). */
    LOGIN_REQUIRED,
    /** Too many requests; try again later. */
    RATE_LIMITED,
    NOT_FOUND,
    PRIVATE,
    NETWORK,
    /** Got a response, but couldn't read posts from it. */
    UNREADABLE,
}

/** Result of reading a profile. */
data class IgProfile(
    val userId: String?,
    val username: String,
    val fullName: String?,
    val avatarUrl: String?,
    val bio: String?,
    val followers: Long?,
    val postCount: Long?,
    val isPrivate: Boolean,
    val posts: List<IgPostData>,
)

/** A post as parsed, before the store adds firstSeen / isNew. */
data class IgPostData(
    val shortcode: String,
    val takenAt: Long?,
    val thumbUrl: String?,
    val caption: String?,
    val isVideo: Boolean,
    val isCarousel: Boolean,
)
