package dev.silas.socialviewer.ig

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
