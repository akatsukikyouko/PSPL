package com.pspl.spatiallive

import com.pspl.spatiallive.content.VrmMorphBinding
import com.pspl.spatiallive.content.vrmMorphWeights
import org.junit.Assert.assertEquals
import org.junit.Test

class VrmMorphWeightsTest {
    @Test
    fun vrmPresetsDriveAvatarSampleTargetsAndKeepChannelOrder() {
        val face = setOf("Face")
        val bindings = listOf(
            VrmMorphBinding(face, "Fcl_EYE_Close", 13, "blink"),
            VrmMorphBinding(face, "Fcl_EYE_Close_R", 14, "blinkright"),
            VrmMorphBinding(face, "Fcl_EYE_Close_L", 15, "blinkleft", 0.5f),
            VrmMorphBinding(face, "Fcl_MTH_A", 39, "aa"),
        )
        val targets = listOf("Fcl_EYE_Close_L", "Fcl_MTH_A", "Fcl_EYE_Close", "Fcl_EYE_Close_R")
        val drivers = vrmMorphWeights("Avatar/Face", targets, bindings)
        val frame = mapOf("eyeBlinkLeft" to 0.8f, "eyeBlinkRight" to 0.2f, "jawOpen" to 0.6f)
        assertEquals(listOf(0.4f, 0.6f, 0.8f, 0.2f), drivers.map { it.weight(frame) })
        assertEquals(listOf(true, true, true, true), drivers.map { it.declared })
    }

    @Test
    fun mocaNamedBlinksKeepTheExistingWeights() {
        val names = listOf("blink", "blinkLeft", "blinkRight")
        val face = setOf("Face")
        val bindings = names.mapIndexed { index, name ->
            VrmMorphBinding(face, name, index, name.lowercase())
        }
        val frame = mapOf("eyeBlinkLeft" to 0.2f, "eyeBlinkRight" to 0.6f)
        val direct = vrmMorphWeights("Face", names, emptyList()).map { it.weight(frame) }
        val declared = vrmMorphWeights("Face", names, bindings).map { it.weight(frame) }
        assertEquals(listOf(0.6f, 0.2f, 0.6f), direct)
        assertEquals(direct, declared)
    }
}
