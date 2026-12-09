package com.pspl.spatiallive.content

internal const val nativeFacePermission = "com.picovr.permission.FACE_TRACKING"

/**
 * Direct access to the headset's own face tracking through PICO's public native client library.
 *
 * PICO Spatial SDK 6.3.4 exposes no face tracking API, but the headset ships
 * `libeyetrackingclient.pxr.so` in `/system_ext/lib64` and lists it in `public.libraries.txt`.
 * Starting "mode 8" through that client yields the same 72-weight array that the immersive
 * PICO SDK reports, with weights 0..51 using the PICO blend shape order already described by
 * `pico-arkit.json` (index 28 = eyeBlinkLeft, 38 = eyeBlinkRight).
 */
internal object FaceCaptureNative {
    val available: Boolean = runCatching { System.loadLibrary("psplface") }.isSuccess

    private external fun nativeStart(): Int
    private external fun nativeRead(out: FloatArray): Int
    private external fun nativeStop()
    private external fun nativeHeadStart(): Int
    private external fun nativeHeadRead(out: FloatArray): Int
    private external fun nativeHandStart(): Int
    private external fun nativeHandRead(hand: Int, mode: Int, out: ByteArray): Int
    private external fun nativeHandJoints(hand: Int, mode: Int, out: FloatArray): Int
    private external fun nativeBodyRead(out: FloatArray): Int
    /** Returns 0 on success, a negative error code otherwise. */
    fun start(): Int = if (available) runCatching { nativeStart() }.getOrDefault(-1) else -1

    /** Fills [out] with 72 blend shape weights. Returns 0 when a sample was read. */
    fun read(out: FloatArray): Int = if (available) runCatching { nativeRead(out) }.getOrDefault(-1) else -1

    fun stop() {
        if (available) runCatching { nativeStop() }
    }

    fun headStart(): Int = if (available) runCatching { nativeHeadStart() }.getOrDefault(-1) else -1

    /** Fills [out] with the raw head pose floats reported by the tracking service. */
    fun headRead(out: FloatArray): Int = if (available) runCatching { nativeHeadRead(out) }.getOrDefault(-1) else -1

    fun handStart(): Int = if (available) runCatching { nativeHandStart() }.getOrDefault(-1) else -1

    fun handRead(hand: Int, mode: Int, out: ByteArray): Int =
        if (available) runCatching { nativeHandRead(hand, mode, out) }.getOrDefault(-1) else -1

    /**
     * Fills [out] with 26 hand joints as `[qx,qy,qz,qw,px,py,pz]` triples.
     * Returns 5 when the hand is tracked, 0 when it is not visible, negative on error.
     */
    fun handJoints(hand: Int, mode: Int, out: FloatArray): Int =
        if (available) runCatching { nativeHandJoints(hand, mode, out) }.getOrDefault(-1) else -1

    /** Raw torso joints from the Swift body algorithm, if the headset estimates them. */
    fun bodyRead(out: FloatArray): Int = if (available) runCatching { nativeBodyRead(out) }.getOrDefault(-1) else -1
}
