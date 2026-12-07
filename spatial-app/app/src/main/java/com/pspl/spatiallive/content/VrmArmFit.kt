package com.pspl.spatiallive.content

import com.pico.spatial.core.math.Vector3
import com.pico.spatial.tracking.body.BodyJoint
import com.pico.spatial.tracking.hmd.HMDPose
import kotlin.math.sqrt

internal data class ArmPose(val shoulder: Vector3, val elbow: Vector3)

internal fun trackedArm(joints: List<BodyJoint>, left: Boolean): ArmPose? {
    val shoulderIndex = if (left) BodyJoint.Index.LEFT_SHOULDER else BodyJoint.Index.RIGHT_SHOULDER
    val elbowIndex = if (left) BodyJoint.Index.LEFT_ELBOW else BodyJoint.Index.RIGHT_ELBOW
    val shoulder = joints.firstOrNull { it.index == shoulderIndex }?.position ?: return null
    val elbow = joints.firstOrNull { it.index == elbowIndex }?.position ?: return null
    return if ((elbow - shoulder).length() in 0.10f..0.65f) ArmPose(shoulder, elbow) else null
}

internal fun estimateArm(
    headset: HMDPose, wrist: Vector3, left: Boolean, upperLength: Float, lowerLength: Float,
): ArmPose {
    val up = Vector3(0f, 1f, 0f)
    val down = Vector3(0f, -1f, 0f)
    val gaze = headset.rotation.rotateVector(Vector3(0f, 0f, -1f))
    val horizontal = Vector3(gaze.x, 0f, gaze.z)
    val forward = if (horizontal.length() > 0.1f) horizontal.normalize() else Vector3(0f, 0f, -1f)
    val outward = Vector3.cross(forward, up).normalize() * if (left) -1f else 1f
    val shoulder = headset.position + outward * 0.17f + down * 0.23f - forward * 0.09f
    val reach = wrist - shoulder
    val distance = reach.length().coerceAtLeast(0.01f)
    val direction = if (reach.length() > 0.001f) reach.normalize() else forward
    val upper = upperLength.coerceIn(0.17f, 0.45f)
    val lower = lowerLength.coerceIn(0.16f, 0.40f)
    val solvedReach = distance.coerceIn(kotlin.math.abs(upper - lower) + 0.01f, upper + lower - 0.005f)
    val along = (upper * upper - lower * lower + solvedReach * solvedReach) / (2f * solvedReach)
    val height = sqrt((upper * upper - along * along).coerceAtLeast(0f))
    val bias = down + outward * 0.45f - forward * 0.15f
    val offAxis = bias - direction * Vector3.dot(bias, direction)
    val bend = if (offAxis.length() > 0.001f) offAxis.normalize() else outward
    val elbow = shoulder + direction * (along * distance / solvedReach) + bend * height
    return ArmPose(shoulder, elbow)
}
