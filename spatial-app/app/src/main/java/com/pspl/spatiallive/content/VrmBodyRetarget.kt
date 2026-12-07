package com.pspl.spatiallive.content

import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.math.Quat
import com.pico.spatial.core.math.Transform
import com.pico.spatial.core.math.Vector3
import com.pico.spatial.tracking.body.BodyJoint
import com.pico.spatial.tracking.body.BodyJoint.Index

internal class VrmBodyRetarget(root: Entity, layout: VrmLayout) {
    private val bones = layout.bones.mapNotNull { (bone, name) ->
        root.findEntity(name)?.convertTransformTo(Transform(), root)?.let { bone to it }
    }.toMap()
    private var worldToModel: Quat? = null

    fun rotations(joints: List<BodyJoint>): Map<String, Quat> {
        val tracked = joints.associate { it.index to it.position }
        val hips = tracked[Index.PELVIS] ?: return emptyMap()
        val leftHip = tracked[Index.LEFT_HIP] ?: return emptyMap()
        val rightHip = tracked[Index.RIGHT_HIP] ?: return emptyMap()
        val waist = tracked[Index.SPINE1] ?: return emptyMap()
        val restHips = bones["hips"] ?: return emptyMap()
        val restSpine = bones["spine"] ?: return emptyMap()
        val restLeft = bones["leftUpperLeg"] ?: return emptyMap()
        val restRight = bones["rightUpperLeg"] ?: return emptyMap()
        val restUp = restSpine.position - restHips.position
        val restAcross = restRight.position - restLeft.position
        val up = waist - hips
        val across = rightHip - leftHip
        if (up.length() < 0.001f || across.length() < 0.001f) return emptyMap()
        val alignment = worldToModel ?: alignBody(up, across, restUp, restAcross).also { worldToModel = it }
        val deltas = mutableMapOf("hips" to alignBody(restUp, restAcross, alignment.rotateVector(up), alignment.rotateVector(across)))
        val relatives = mutableMapOf<String, Quat>()
        fun save(name: String, parent: Quat, delta: Quat, restRotation: Quat) {
            relatives[name] = restRotation.conjugate() * parent.conjugate() * delta * restRotation
            deltas[name] = delta
        }
        save("hips", Quat.identity(), deltas.getValue("hips"), restHips.quaternion)
        for (link in bodyLinks) {
            val from = bones[link.bone] ?: continue
            val to = link.endBones.firstNotNullOfOrNull(bones::get) ?: continue
            val liveFrom = tracked[link.from] ?: continue
            val liveTo = tracked[link.to] ?: continue
            val parent = link.parents.firstNotNullOfOrNull(deltas::get) ?: continue
            val desired = alignment.rotateVector(liveTo - liveFrom)
            val current = parent.rotateVector(to.position - from.position)
            save(link.bone, parent, (between(current, desired) * parent).normalize(), from.quaternion)
        }
        return relatives
    }

    fun reset() { worldToModel = null }
}

private fun alignBody(fromUp: Vector3, fromAcross: Vector3, toUp: Vector3, toAcross: Vector3): Quat {
    val tilt = between(fromUp, toUp)
    val up = toUp.normalize()
    val across = tilt.rotateVector(fromAcross)
    val level = across - up * Vector3.dot(across, up)
    val target = toAcross - up * Vector3.dot(toAcross, up)
    return (between(level, target) * tilt).normalize()
}

private data class BodyLink(
    val bone: String, val parents: List<String>, val endBones: List<String>, val from: Index, val to: Index,
)

private val torsoParents = listOf("upperChest", "chest", "spine", "hips")
private val bodyLinks = listOf(
    BodyLink("spine", listOf("hips"), listOf("chest", "upperChest", "neck"), Index.SPINE1, Index.SPINE2),
    BodyLink("chest", listOf("spine", "hips"), listOf("upperChest", "neck"), Index.SPINE2, Index.SPINE3),
    BodyLink("upperChest", listOf("chest", "spine", "hips"), listOf("neck"), Index.SPINE3, Index.NECK),
    BodyLink("neck", torsoParents, listOf("head"), Index.NECK, Index.HEAD),
    BodyLink("leftShoulder", torsoParents, listOf("leftUpperArm"), Index.LEFT_COLLAR, Index.LEFT_SHOULDER),
    BodyLink("rightShoulder", torsoParents, listOf("rightUpperArm"), Index.RIGHT_COLLAR, Index.RIGHT_SHOULDER),
    BodyLink("leftUpperArm", listOf("leftShoulder") + torsoParents, listOf("leftLowerArm"), Index.LEFT_SHOULDER, Index.LEFT_ELBOW),
    BodyLink("rightUpperArm", listOf("rightShoulder") + torsoParents, listOf("rightLowerArm"), Index.RIGHT_SHOULDER, Index.RIGHT_ELBOW),
    BodyLink("leftLowerArm", listOf("leftUpperArm"), listOf("leftHand"), Index.LEFT_ELBOW, Index.LEFT_WRIST),
    BodyLink("rightLowerArm", listOf("rightUpperArm"), listOf("rightHand"), Index.RIGHT_ELBOW, Index.RIGHT_WRIST),
    BodyLink("leftHand", listOf("leftLowerArm"), listOf("leftMiddleProximal"), Index.LEFT_WRIST, Index.LEFT_HAND),
    BodyLink("rightHand", listOf("rightLowerArm"), listOf("rightMiddleProximal"), Index.RIGHT_WRIST, Index.RIGHT_HAND),
    BodyLink("leftUpperLeg", listOf("hips"), listOf("leftLowerLeg"), Index.LEFT_HIP, Index.LEFT_KNEE),
    BodyLink("rightUpperLeg", listOf("hips"), listOf("rightLowerLeg"), Index.RIGHT_HIP, Index.RIGHT_KNEE),
    BodyLink("leftLowerLeg", listOf("leftUpperLeg"), listOf("leftFoot"), Index.LEFT_KNEE, Index.LEFT_ANKLE),
    BodyLink("rightLowerLeg", listOf("rightUpperLeg"), listOf("rightFoot"), Index.RIGHT_KNEE, Index.RIGHT_ANKLE),
    BodyLink("leftFoot", listOf("leftLowerLeg"), listOf("leftToes"), Index.LEFT_ANKLE, Index.LEFT_FOOT),
    BodyLink("rightFoot", listOf("rightLowerLeg"), listOf("rightToes"), Index.RIGHT_ANKLE, Index.RIGHT_FOOT),
)
