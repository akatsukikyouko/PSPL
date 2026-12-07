package com.pspl.spatiallive.content

import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.SkeletonPoseComponent
import com.pico.spatial.core.math.Quat
import com.pico.spatial.core.math.Transform
import com.pico.spatial.core.math.Vector3
import com.pico.spatial.tracking.hand.HandJoint.Index
import com.pico.spatial.tracking.hand.HandPose

internal class VrmLimbRig(
    private val model: Entity,
    private val reference: Entity,
    private val layout: VrmLayout,
    private val side: String,
) {
    private val rest = mutableMapOf<Int, Transform>()
    private fun frame(index: Int): Transform? = rest[index] ?: model.findEntity("$flatJointPrefix$index")
        ?.convertTransformTo(Transform(), reference)?.also { rest[index] = it }
    private fun bone(name: String): Int = checkNotNull(layout.boneNodes[side + name]) { "VRM 缺少 $side$name 骨骼。" }
    private val upper = bone("UpperArm")
    private val elbow = bone("LowerArm")
    private val wrist = bone("Hand")
    private val shoulderRest = checkNotNull(frame(upper))
    private val elbowRest = checkNotNull(frame(elbow))
    private val wristRest = checkNotNull(frame(wrist))
    val wristPosition = wristRest.position
    val upperLength = (elbowRest.position - shoulderRest.position).length()
    val lowerLength = (wristRest.position - elbowRest.position).length()
    val palmForward = checkNotNull(frame(bone("MiddleProximal"))).position - wristPosition
    val palmAcross = checkNotNull(frame(bone("IndexProximal"))).position - checkNotNull(frame(bone("LittleProximal"))).position

    private val fingers = fingerSegments.mapNotNull { (name, tracking) ->
        val parts = if (name == "Thumb" && !layout.legacy) thumbSegments else standardSegments
        val chain = parts.map { layout.boneNodes[side + name + it] }
        if (chain.any { it == null || frame(it) == null }) return@mapNotNull null
        val nodes = chain.filterNotNull()
        nodes.mapIndexed { index, node ->
            val current = rest.getValue(node).position
            val previous = nodes.getOrNull(index - 1)?.let { rest.getValue(it).position }
            val next = nodes.getOrNull(index + 1)?.let { rest.getValue(it).position }
            FingerBone(node, tracking[index], tracking[index + 1], if (next == null) current - checkNotNull(previous) else next - current)
        }
    }
    private val drivers = setOf(upper, elbow, wrist) + fingers.flatten().map { it.node }
    private val skins = model.findSkinnedMeshEntity().mapNotNull { mesh ->
        val pose = SkeletonPoseComponent()
        mesh.components.set(pose)
        val bindings = pose.getJointNames().mapNotNull { name ->
            val node = name.substringAfterLast('/').substringAfterLast('|')
                .takeIf { it.startsWith(flatJointPrefix) }?.removePrefix(flatJointPrefix)?.toIntOrNull()
                ?: return@mapNotNull null
            var driver = node
            while (driver in layout.parents.indices && driver !in drivers) driver = layout.parents[driver]
            if (driver !in drivers || node == wrist) return@mapNotNull null
            val bindingRest = pose.getJointTransform(name) ?: return@mapNotNull null
            val sourceRest = frame(node) ?: return@mapNotNull null
            val driverRest = frame(driver) ?: return@mapNotNull null
            JointBinding(name, node, driver, bindingRest, sourceRest, driverRest)
        }
        if (bindings.isEmpty()) null else Skin(pose, bindings)
    }
    val drivenJoints = (skins.flatMap { it.bindings }.map { it.node }.toSet() intersect
        fingers.flatten().map { it.node }.toSet()).size
    val armJoints = (skins.flatMap { it.bindings }.map { it.node }.toSet() intersect setOf(upper, elbow)).size

    fun apply(hand: HandPose, worldToHand: Quat, arm: ArmPose, trackedWrist: Vector3, scale: Float): Boolean {
        fun position(point: Vector3) = wristPosition + worldToHand.rotateVector(point - trackedWrist) * (1f / scale)
        val shoulderPoint = position(arm.shoulder)
        val elbowPoint = position(arm.elbow)
        val upperDelta = between(elbowRest.position - shoulderRest.position, elbowPoint - shoulderPoint)
        val elbowDelta = (between(upperDelta.rotateVector(wristPosition - elbowRest.position), wristPosition - elbowPoint) *
            upperDelta).normalize()
        val targets = mutableMapOf(
            upper to LimbTarget(shoulderPoint, upperDelta),
            elbow to LimbTarget(elbowPoint, elbowDelta),
            wrist to LimbTarget(wristPosition, Quat.identity()),
        )
        for (chain in fingers) {
            var parentDelta = Quat.identity()
            for (bone in chain) {
                val start = hand[bone.from].position
                val direction = worldToHand.rotateVector(hand[bone.to].position - start)
                val delta = (between(parentDelta.rotateVector(bone.restDirection), direction) * parentDelta).normalize()
                targets[bone.node] = LimbTarget(position(start), delta)
                parentDelta = delta
            }
        }

        var accepted = true
        for (skin in skins) {
            for (joint in skin.bindings) {
                val target = targets.getValue(joint.driver)
                val source = joint.sourceRest
                val worldPosition = target.position + target.delta.rotateVector(source.position - joint.driverRest.position)
                val rest = joint.poseRest
                val modelToPose = rest.quaternion * source.quaternion.conjugate()
                val updated = Transform(
                    rest.position + modelToPose.rotateVector(worldPosition - source.position),
                    (modelToPose * target.delta * source.quaternion).normalize(),
                    rest.scale,
                )
                if (!skin.pose.setJointTransform(joint.name, updated)) accepted = false
            }
        }
        return accepted
    }
}

private data class FingerBone(val node: Int, val from: Index, val to: Index, val restDirection: Vector3)
private data class LimbTarget(val position: Vector3, val delta: Quat)
private data class JointBinding(
    val name: String, val node: Int, val driver: Int,
    val poseRest: Transform, val sourceRest: Transform, val driverRest: Transform,
)
private data class Skin(val pose: SkeletonPoseComponent, val bindings: List<JointBinding>)

private val standardSegments = listOf("Proximal", "Intermediate", "Distal")
private val thumbSegments = listOf("Metacarpal", "Proximal", "Distal")
private val fingerSegments = listOf(
    "Thumb" to listOf(Index.THUMB_METACARPAL, Index.THUMB_PROXIMAL, Index.THUMB_DISTAL, Index.THUMB_TIP),
    "Index" to listOf(Index.INDEX_PROXIMAL, Index.INDEX_INTERMEDIATE, Index.INDEX_DISTAL, Index.INDEX_TIP),
    "Middle" to listOf(Index.MIDDLE_PROXIMAL, Index.MIDDLE_INTERMEDIATE, Index.MIDDLE_DISTAL, Index.MIDDLE_TIP),
    "Ring" to listOf(Index.RING_PROXIMAL, Index.RING_INTERMEDIATE, Index.RING_DISTAL, Index.RING_TIP),
    "Little" to listOf(Index.LITTLE_PROXIMAL, Index.LITTLE_INTERMEDIATE, Index.LITTLE_DISTAL, Index.LITTLE_TIP),
)
