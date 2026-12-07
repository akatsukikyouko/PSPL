package com.pspl.spatiallive.content

import android.util.Log
import com.pico.spatial.tracking.hand.HandTrackingProvider
import com.pico.spatial.tracking.hmd.HMDTrackingProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Diagnostic: reports whether the Spatial SDK tracking providers work while the app stays in
 * shared space. They are annotated `@RequiredFullSpace`, and on Space Pro they answer
 * `NOT_IN_FULL_SPACE`, which is why head and hand data go through the native client instead.
 */
internal object TrackingProbe {
    private const val tag = "PSPLTrack"
    private var hmdJob: Job? = null
    private var handJob: Job? = null

    fun start(scope: CoroutineScope) {
        if (hmdJob != null) return
        hmdJob = scope.launch(Dispatchers.Default) {
            val provider = HMDTrackingProvider()
            Log.i(tag, "hmd support=${provider.supportState}")
            runCatching { provider.start() }.onSuccess { Log.i(tag, "hmd start=$it") }
                .onFailure { Log.i(tag, "hmd start failed: ${it.message}") }
        }
        handJob = scope.launch(Dispatchers.Default) {
            val provider = HandTrackingProvider()
            Log.i(tag, "hand support=${provider.supportState}")
            runCatching { provider.start() }.onSuccess { Log.i(tag, "hand start=$it") }
                .onFailure { Log.i(tag, "hand start failed: ${it.message}") }
        }
    }

    /** Dumps the raw native hand state so the joint layout can be reverse engineered. */
    fun dumpHands(scope: CoroutineScope) {
        scope.launch(Dispatchers.Default) {
            val started = FaceCaptureNative.handStart()
            Log.i(tag, "nativeHand start=$started")
            if (started != 0) return@launch
            val buffer = ByteArray(2048)
            val logged = mutableSetOf<String>()
            val deadline = System.currentTimeMillis() + 5 * 60_000
            var index = 0
            while (System.currentTimeMillis() < deadline) {
                val hand = index % 2
                val mode = (index / 2) % 4
                val result = FaceCaptureNative.handRead(hand, mode, buffer)
                val key = "h$hand-m$mode"
                if (result == 0 && key !in logged && buffer.any { it != 0.toByte() }) {
                    logged += key
                    Log.i(tag, "hand hex $key " + buffer.take(320).joinToString("") { "%02x".format(it) })
                }
                index++
                Thread.sleep(33)
            }
            Log.i(tag, "hand dump done hits=$logged")
        }
    }
}
