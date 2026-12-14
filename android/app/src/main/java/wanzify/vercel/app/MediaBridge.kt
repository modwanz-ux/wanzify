package wanzify.vercel.app

object MediaBridge {
    @Volatile
    var service: BackgroundAudioService? = null

    @Volatile
    var onCommand: ((action: String, value: Long) -> Unit)? = null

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
