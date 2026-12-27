package com.salt.video

import android.opengl.EGL14
import com.edde746.mpv.MpvPlayer

// A 10-bit BT.2020 PQ window for GLES output: software decoding and rotated video cannot
// use the MediaCodec plane. The colour space is fixed when EGL creates the window.
internal object MpvHdrSurface {
    @Volatile private var broken = false
    private val supported by lazy { runCatching(::probe).getOrDefault(false) }

    fun enable(p: MpvPlayer): Boolean {
        if (broken || !supported) return false
        val ready = p.tune("egl-output-format", "rgb10_a2") && p.tune("android-surface-colorspace", "bt2020-pq") &&
            p.tune("target-prim", "bt.2020") && p.tune("target-trc", "pq") &&
            // Any gpu-context change rebuilds the output; "auto" still resolves to the Android one.
            p.tune("gpu-context", "auto")
        if (!ready) {
            broken = true
            p.tune("target-trc", "auto")
            p.tune("target-prim", "auto")
            p.tune("android-surface-colorspace", "auto")
            p.tune("egl-output-format", "auto")
        }
        return ready
    }

    fun reject() { broken = true }

    // mpv fails outright on a missing config and only warns on a missing colour space,
    // which would show PQ code values as SDR. Ask before setting either.
    private fun probe(): Boolean {
        val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val version = IntArray(2)
        if (display == EGL14.EGL_NO_DISPLAY || !EGL14.eglInitialize(display, version, 0, version, 1)) return false
        if (EGL14.eglQueryString(display, EGL14.EGL_EXTENSIONS)?.split(' ')
                ?.contains("EGL_EXT_gl_colorspace_bt2020_pq") != true) return false
        val wanted = intArrayOf(EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT, EGL14.EGL_RED_SIZE, 10, EGL14.EGL_GREEN_SIZE, 10,
            EGL14.EGL_BLUE_SIZE, 10, EGL14.EGL_ALPHA_SIZE, 2, EGL14.EGL_NONE)
        val count = IntArray(1)
        return EGL14.eglChooseConfig(display, wanted, 0, null, 0, 0, count, 0) && count[0] > 0
    }
}
