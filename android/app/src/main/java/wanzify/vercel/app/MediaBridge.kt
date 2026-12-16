package wanzify.vercel.app

object MediaBridge {
    @Volatile
    var service: BackgroundAudioService? = null

    @Volatile
    var accessibilityService: WanzifyAccessibilityService? = null

    @Volatile
    var isAppInForeground: Boolean = true

    @Volatile
    var pendingOpenNowPlaying: Boolean = false

    @Volatile
    var pendingOpenCapsuleSettings: Boolean = false

    @Volatile
    var onCommand: ((action: String, value: Long) -> Unit)? = null

    @Volatile
    var onOpenCapsuleSettings: (() -> Unit)? = null

    @Volatile
    var onWebIslandVisibilityChange: ((hideWebIsland: Boolean) -> Unit)? = null

    @Volatile
    var pendingTitle: String? = null
    @Volatile
    var pendingArtist: String? = null
    @Volatile
    var pendingAlbum: String? = null
    @Volatile
    var pendingArtworkUrl: String? = null
    @Volatile
    var pendingState: String? = null

    fun dispatchCommand(action: String, value: Long = 0L) {
        onCommand?.invoke(action, value)
    }
}
