package wanzify.vercel.app

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.view.accessibility.AccessibilityEvent

class WanzifyAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        MediaBridge.accessibilityService = this
        MediaBridge.service?.getDynamicIsland()?.onOverlayLayerChanged()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Sengaja dikosongkan: layanan hanya dipakai agar Dynamic Island bisa tampil di atas status bar
    }

    override fun onInterrupt() {
        // Tidak ada proses yang perlu dihentikan
    }

    override fun onUnbind(intent: Intent?): Boolean {
        if (MediaBridge.accessibilityService === this) {
            MediaBridge.accessibilityService = null
        }
        MediaBridge.service?.getDynamicIsland()?.onOverlayLayerChanged()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        if (MediaBridge.accessibilityService === this) {
            MediaBridge.accessibilityService = null
        }
        MediaBridge.service?.getDynamicIsland()?.onOverlayLayerChanged()
        super.onDestroy()
    }
}
