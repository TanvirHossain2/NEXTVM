package com.nextvm.core.vm.display

import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import com.nextvm.core.vm.engine.VmEngine
import timber.log.Timber

/**
 * Custom SurfaceView that displays the guest VM's screen output and
 * forwards touch events to the guest.
 *
 * Architecture:
 * ```
 * Guest Android → SurfaceFlinger → VirtIO GPU → QEMU → VNC →
 *   → DisplayBridge (C++) → ANativeWindow → This SurfaceView
 *
 * User touch → This SurfaceView → VmEngine → QemuBridge (JNI) →
 *   → InputBridge (C++) → QEMU Monitor → VirtIO Input → Guest
 * ```
 *
 * Usage in Compose:
 * ```
 * AndroidView(factory = { context ->
 *     VmDisplayView(context).apply {
 *         attachToEngine(vmEngine)
 *     }
 * })
 * ```
 */
class VmDisplayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : SurfaceView(context, attrs), SurfaceHolder.Callback {

    private var engine: VmEngine? = null
    private var guestWidth: Int = 720
    private var guestHeight: Int = 1280

    init {
        holder.addCallback(this)
        isFocusable = true
        isFocusableInTouchMode = true
    }

    /**
     * Attach this display to a VmEngine instance.
     */
    fun attachToEngine(vmEngine: VmEngine) {
        engine = vmEngine
    }

    /**
     * Set the guest display resolution for coordinate scaling.
     */
    fun setGuestResolution(width: Int, height: Int) {
        guestWidth = width
        guestHeight = height
    }

    // -- SurfaceHolder.Callback --

    override fun surfaceCreated(holder: SurfaceHolder) {
        Timber.i("Display surface created")
        engine?.setSurface(holder.surface)
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        Timber.i("Display surface changed: ${width}x${height}")
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        Timber.i("Display surface destroyed")
        engine?.setSurface(null)
    }

    // -- Touch forwarding --

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val engine = this.engine ?: return super.onTouchEvent(event)

        // Scale host coordinates to guest coordinates
        val scaleX = guestWidth.toFloat() / width.toFloat()
        val scaleY = guestHeight.toFloat() / height.toFloat()

        val guestX = (event.x * scaleX).toInt()
        val guestY = (event.y * scaleY).toInt()

        engine.sendTouchEvent(
            action = event.action and MotionEvent.ACTION_MASK,
            x = guestX,
            y = guestY,
            pointerId = 0,
        )

        return true
    }
}
