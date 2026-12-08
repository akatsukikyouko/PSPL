package com.pspl.spatiallive.content

import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.ModelComponent
import com.pico.spatial.core.ecs.SkeletonPoseComponent
import com.pico.spatial.core.math.Quat
import com.pico.spatial.core.math.Transform
import com.pico.spatial.core.math.Vector3
import com.pico.spatial.tracking.hand.HandJoint
import com.pico.spatial.tracking.hand.HandPose
import com.pico.spatial.tracking.body.BodyTrackingData
import org.json.JSONObject
import java.io.BufferedInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt
import kotlin.math.acos
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sign

internal data class VrmLayout(
    val bones: Map<String, String>, val legacy: Boolean, val boneNodes: Map<String, Int>, val parents: IntArray,
    val secondaryPoseModel: VrmSecondaryPoseModel? = null,
    val morphBindings: List<VrmMorphBinding> = emptyList(),
)

internal fun BufferedInputStream.readVrmLayout(): VrmLayout? {
    mark(8 * 1024 * 1024 + 20)
    try {
        val bytes = readNBytes(20)
        if (bytes.size != 20 || bytes.copyOfRange(0, 4).decodeToString() != "glTF") return null
        val header = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val length = header.getInt(12)
        if (length !in 2..(8 * 1024 * 1024) || header.getInt(16) != 0x4e4f534a) return null
        val scene = JSONObject(readNBytes(length).decodeToString().trimEnd('\u0000'))
        val extensions = scene.optJSONObject("extensions") ?: return null
        val nodes = scene.optJSONArray("nodes") ?: return null
        fun name(index: Int): String? = nodes.optJSONObject(index)?.optString("name")?.takeIf(String::isNotBlank)
        val normalized = extensions.optJSONObject("VRMC_vrm")?.optJSONObject("humanoid")?.optJSONObject("humanBones")
        val legacy = extensions.optJSONObject("VRM")?.optJSONObject("humanoid")?.optJSONArray("humanBones")
        val boneNodes = when {
            normalized != null -> normalized.keys().asSequence().mapNotNull { key ->
                normalized.optJSONObject(key)?.optInt("node", -1)?.takeIf { it >= 0 }?.let { key to it }
            }.toMap()
            legacy != null -> List(legacy.length()) { legacy.getJSONObject(it) }
                .associate { it.getString("bone") to it.optInt("node", -1) }
            else -> return null
        }
        val parents = gltfNodeParents(nodes)
        return VrmLayout(
            boneNodes.mapNotNull { (key, index) -> name(index)?.let { key to it } }.toMap(),
            legacy = normalized == null,
            boneNodes = boneNodes,
            parents = parents,
            secondaryPoseModel = readVrmSecondaryPoseModel(scene, nodes, parents),
            morphBindings = readVrmMorphBindings(scene, nodes, extensions),
        )
    } finally { reset() }
}

private fun lengthOf(v: Vector3): Float = kotlin.math.sqrt(v.x * v.x + v.y * v.y + v.z * v.z)

// How strongly a wrist offset (metres, head-relative) tips the upper arm away from hanging.
private const val armGain = 1.8f

internal class AvatarRig(root: Entity, val layout: VrmLayout) {
    private val basis = if (layout.legacy) Quat() else Quat(0f, 1f, 0f, 0f)
    private val bodyRetarget = VrmBodyRetarget(root, layout)
    private var bodyBones = emptySet<String>()
    private val skins = root.findSkinnedMeshEntity().mapNotNull { mesh ->
        mesh.components[ModelComponent::class.java] ?: return@mapNotNull null
        val pose = SkeletonPoseComponent()
        mesh.components.set(pose)
        val names = pose.getJointNames().toSet()
        if (names.isEmpty()) return@mapNotNull null
        val joints = layout.bones.mapNotNull { (key, name) ->
            val runtimeName = name.takeIf { it in names } ?: names.singleOrNull { it.endsWith("/$name") }
            val rest = runtimeName?.let(pose::getJointTransform)
            if (runtimeName == null || rest == null) null else key to Joint(pose, runtimeName, rest)
        }.toMap()
        Skin(joints, root, layout, pose, names)
    }
    private val secondaryPoseInputs = if (layout.secondaryPoseModel == null) emptyMap() else buildMap {
        for (skin in skins) for ((bone, joint) in skin.joints) {
            layout.boneNodes[bone]?.let { index -> if (index !in this) put(index, joint) }
        }
    }
    private var secondaryBindingLogged = false

    private var nativeLogTicks = 0
    private var lastCalibration = -1
    private val neutralWrist = mutableMapOf<String, Vector3>()
    @Volatile var secondaryPoseInput = emptyMap<Int, Quat>()
        private set
    @Volatile var secondaryPoseDeltas = emptyMap<Int, Quat>()

    init { update(null, null) }

    fun update(
        head: HeadMotion?,
        hands: TrackedHands?,
        body: BodyTrackingData? = null,
        nativeHead: HeadMotion? = null,
        nativeHands: Map<String, NativeHand> = emptyMap(),
        calibration: Int = 0,
    ) {
        val rotations = body?.bodyPose?.bodyJoints?.let(bodyRetarget::rotations).orEmpty()
        if (body == null && bodyBones.isNotEmpty()) bodyRetarget.reset()
        if (calibration != lastCalibration) {
            lastCalibration = calibration
            neutralWrist.clear()
            if (nativeHead != null) {
                for ((side, hand) in nativeHands) {
                    val wrist = hand.joints["WRIST"] ?: continue
                    neutralWrist[side] = nativeHead.rotation.conjugate()
                        .rotateVector(wrist - nativeHead.position)
                }
            }
            android.util.Log.i("PSPLRig", "hand calibration neutral=$neutralWrist")
        }
        if (nativeHands.isNotEmpty() && ++nativeLogTicks % 120 == 0) {
            val left = nativeHands["left"]
            val right = nativeHands["right"]
            android.util.Log.i(
                "PSPLRig",
                "native hands keys=${nativeHands.keys} leftJoints=${left?.joints?.size} " +
                    "leftWrist=${left?.joints?.get("WRIST")} rightWrist=${right?.joints?.get("WRIST")}",
            )
        }
        for (skin in skins) {
            for (bone in bodyBones - rotations.keys) {
                skin.joints[bone]?.let { it.setRotation(it.rest.quaternion) }
            }
            for ((bone, rotation) in rotations) {
                skin.joints[bone]?.let { it.setRotation((it.rest.quaternion * rotation).normalize()) }
            }
            skin.head?.let { joint ->
                val delta = head?.rotation ?: Quat()
                joint.setRotation((basis * delta * basis.conjugate()) * joint.rest.quaternion)
            }
            // A real spine follows the head, so the silhouette does not stay rigid. The arms are
            // children of the chest, so they get the inverse afterwards to stay hand-driven.
            val torsoDelta = head?.rotation?.let { scaleRotation(it, 0.30f) }
            val torsoRig = torsoDelta?.let { basis * it * basis.conjugate() }
            skin.chest?.let { joint ->
                joint.setRotation(
                    if (torsoRig == null) joint.rest.quaternion
                    else torsoRig * joint.rest.quaternion,
                )
            }
            val torsoCompensation = torsoRig?.conjugate() ?: Quat()
            if (rotations.isEmpty()) {
                if (nativeHands.isNotEmpty()) {
                    skin.left.applyNative(nativeHands["left"], nativeHead, torsoCompensation, neutralWrist["left"])
                    skin.right.applyNative(nativeHands["right"], nativeHead, torsoCompensation, neutralWrist["right"])
                } else {
                    skin.left.apply(hands?.left, hands?.head)
                    skin.right.apply(hands?.right, hands?.head)
                }
            } else {
                skin.left.applyFingers(hands?.left?.handJoints?.associate { it.index.name to it.position }.orEmpty())
                skin.right.applyFingers(hands?.right?.handJoints?.associate { it.index.name to it.position }.orEmpty())
            }
        }
        if (layout.secondaryPoseModel != null) {
            // Capture the humanoid pose before the solver's output changes any skeleton joints.
            secondaryPoseInput = secondaryPoseInputs.mapValues { (_, joint) ->
                joint.rest.quaternion.conjugate() * joint.localRotation
            }
            val deltas = secondaryPoseDeltas
            for (skin in skins) skin.applySecondaryPose(deltas)
            if (deltas.isNotEmpty() && !secondaryBindingLogged) {
                secondaryBindingLogged = true
                val applied = deltas.keys.count { index -> skins.any { it.hasSecondaryBinding(index) } }
                android.util.Log.i("PSPLSpring", "Applied $applied/${deltas.size} secondary joints to Spatial skeletons")
            }
        }
        bodyBones = rotations.keys
    }

    /** Normalized-lerp from identity toward [rotation], keeping the axis and shortening it. */
    private fun scaleRotation(rotation: Quat, amount: Float): Quat {
        val sign = if (rotation.w < 0f) -1f else 1f
        val x = rotation.x * amount * sign
        val y = rotation.y * amount * sign
        val z = rotation.z * amount * sign
        val w = 1f - amount + rotation.w * amount * sign
        val length = kotlin.math.sqrt(x * x + y * y + z * z + w * w).coerceAtLeast(1e-6f)
        return Quat(x / length, y / length, z / length, w / length)
    }

    private inner class Skin(
        val joints: Map<String, Joint>,
        root: Entity,
        layout: VrmLayout,
        private val pose: SkeletonPoseComponent,
        private val jointNames: Set<String>,
    ) {
        val head = joints["head"]
        val chest = joints["chest"] ?: joints["upperChest"] ?: joints["spine"]
        private val secondaryJoints = mutableMapOf<Int, Joint?>()

        fun hasSecondaryBinding(index: Int): Boolean = secondaryJoints[index] != null

        fun applySecondaryPose(deltas: Map<Int, Quat>) {
            val model = layout.secondaryPoseModel ?: return
            for ((index, delta) in deltas) {
                if (index !in secondaryJoints) {
                    val name = model.nodeNames.getOrNull(index)
                    val runtimeName = name?.let { it.takeIf(jointNames::contains)
                        ?: jointNames.singleOrNull { candidate -> candidate.endsWith("/$it") } }
                    secondaryJoints[index] = runtimeName?.let { key ->
                        joints.values.firstOrNull { it.name == key }
                            ?: pose.getJointTransform(key)?.let { Joint(pose, key, it) }
                    }
                }
                secondaryJoints[index]?.let { joint ->
                    pose.setJointRotation(joint.name, (joint.rest.quaternion * delta).normalize())
                }
            }
        }

        val left = Arm("left", joints, root, layout)
        val right = Arm("right", joints, root, layout)

        init {
            android.util.Log.i(
                "PSPLRig",
                "bones head=${head != null} chest=${chest != null} " +
                    "left=${left.describe()} right=${right.describe()} " +
                    "names=${joints.keys.filter { it.contains("Arm", true) || it.contains("Hand", true) || it.contains("houlder", true) }}",
            )
        }
    }

    private inner class Arm(private val side: String, joints: Map<String, Joint>, root: Entity, layout: VrmLayout) {
        private val shoulder = joints[side + "UpperArm"]
        private val elbow = joints[side + "LowerArm"]
        private val wrist = joints[side + "Hand"]
        private val upperLength = elbow?.rest?.position?.let(::lengthOf)?.takeIf { it > 0.01f } ?: 0.26f
        private val lowerLength = wrist?.rest?.position?.let(::lengthOf)?.takeIf { it > 0.01f } ?: 0.24f
        private val restDirection = elbow?.rest?.position ?: Vector3.ZERO
        private val lower = relaxedArmDirection(root, layout, side, restDirection)
        private val fingers = listOf("Thumb", "Index", "Middle", "Ring", "Little").flatMap { finger ->
            val segments = if (finger == "Thumb") listOf("Metacarpal", "Proximal", "Distal") else listOf("Proximal", "Intermediate", "Distal")
            segments.mapIndexedNotNull { index, segment ->
                val boneSegment = if (finger == "Thumb" && layout.legacy)
                    listOf("Proximal", "Intermediate", "Distal")[index] else segment
                val bone = joints[side + finger + boneSegment] ?: return@mapIndexedNotNull null
                val name = finger.uppercase()
                val previous = when {
                    index != 0 -> name + "_" + segments[index - 1].uppercase()
                    finger == "Thumb" -> "WRIST"
                    else -> name + "_METACARPAL"
                }
                Finger(
                    bone, previous, name + "_" + segment.uppercase(),
                    name + "_" + (segments.getOrNull(index + 1)?.uppercase() ?: "TIP"),
                )
            }
        }

        fun apply(tracked: HandPose?, headset: com.pico.spatial.tracking.hmd.HMDPose?) {
            val incoming = tracked?.handJoints?.associateBy { it.index.name }.orEmpty()
            val trackedWrist = incoming["WRIST"]
            val local = if (trackedWrist != null && headset != null)
                basis.rotateVector(headset.rotation.conjugate().rotateVector(trackedWrist.position - headset.position)) else null
            if (shoulder != null) {
                val direction = if (local == null) lower else Vector3(
                    local.x - (if (side == "left") 0.16f else -0.16f),
                    local.y + 0.22f, local.z,
                )
                shoulder.setRotation(shoulder.rest.quaternion * between(restDirection, direction))
            }
            if (wrist != null) {
                val rotation = if (trackedWrist != null && headset != null)
                    basis * headset.rotation.conjugate() * trackedWrist.rotation * basis.conjugate() else Quat()
                wrist.setRotation(wrist.rest.quaternion * rotation)
            }
            applyFingers(incoming.mapValues { it.value.position })
        }

        fun describe(): String =
            "shoulder=${shoulder != null} elbow=${elbow != null} wrist=${wrist != null} fingers=${fingers.size}"

        /** Wrist-only variant for the headset's own hand tracking (no finger joints yet). */
        fun applyNative(
            native: NativeHand?,
            headset: HeadMotion?,
            torsoCompensation: Quat = Quat(),
            neutral: Vector3? = null,
        ) {
            if (native == null) {
                shoulder?.setRotation(shoulder.rest.quaternion)
                elbow?.setRotation(elbow.rest.quaternion)
                wrist?.setRotation(wrist.rest.quaternion)
                return
            }
            val wristJoint = native.joints["WRIST"]
            val local = if (wristJoint != null && headset != null)
                basis.rotateVector(headset.rotation.conjugate().rotateVector(wristJoint - headset.position)) else null
            if (shoulder != null) {
                // Calibrated delta: the wrist position captured at "recalibrate" is the resting
                // pose, so the arm swings by how far the hand has moved from it.
                val direction = if (local == null) lower else {
                    val base = neutral ?: Vector3(0f, -0.35f, -0.25f)
                    Vector3(
                        (local.x - base.x) * armGain,
                        -1f + (local.y - base.y) * armGain,
                        (local.z - base.z) * armGain,
                    ).normalize()
                }
                shoulder.setRotation(torsoCompensation * (shoulder.rest.quaternion * between(restDirection, direction)))
            }
            if (elbow != null) {
                // Two-bone approximation: the closer the hand gets, the more the elbow folds.
                val reach = local?.let { lengthOf(it) } ?: (upperLength + lowerLength)
                val extension = (reach / (upperLength + lowerLength)).coerceIn(0.15f, 1f)
                val bend = (1f - extension) * 1.9f
                elbow.setRotation(elbow.rest.quaternion * Quat(Vector3(1f, 0f, 0f), bend))
            }
            if (wrist != null) {
                val rotation = if (headset != null)
                    basis * headset.rotation.conjugate() * native.wristRotation * basis.conjugate() else Quat()
                wrist.setRotation(wrist.rest.quaternion * rotation)
            }
            applyFingers(native.joints)
        }

        fun applyFingers(incoming: Map<String, Vector3>) {
            for (finger in fingers) {
                val previous = incoming[finger.previous]
                val current = incoming[finger.current]
                val following = incoming[finger.following]
                val angle = if (previous != null && current != null && following != null)
                    bend(previous, current, following) else 0f
                val sign = if (side == "left") -1f else 1f
                val curl = Quat(0f, 0f, sin(angle / 2) * sign, cos(angle / 2))
                finger.joint.setRotation(finger.joint.rest.quaternion * curl)
            }
        }
    }
}

private fun relaxedArmDirection(root: Entity, layout: VrmLayout, side: String, localDirection: Vector3): Vector3 {
    val name = layout.bones[side + "UpperArm"]
    val rotation = name?.let { root.findEntity(it) }?.convertTransformTo(Transform(), root)?.quaternion
    val modelDirection = rotation?.rotateVector(localDirection) ?: localDirection
    if (abs(modelDirection.x) <= 2 * abs(modelDirection.y)) return localDirection
    val lowered = Vector3(0.30f * sign(modelDirection.x), -0.95f, modelDirection.z)
    return rotation?.conjugate()?.rotateVector(lowered) ?: lowered
}

private data class Joint(val pose: SkeletonPoseComponent, val name: String, val rest: Transform) {
    var localRotation: Quat = rest.quaternion
        private set

    fun setRotation(rotation: Quat) {
        localRotation = rotation
        pose.setJointRotation(name, rotation)
    }
}

private data class Finger(val joint: Joint, val previous: String, val current: String, val following: String)

private fun bend(previous: Vector3, current: Vector3, following: Vector3): Float {
    val first = (current - previous).normalize()
    val second = (following - current).normalize()
    val cosine = first.x * second.x + first.y * second.y + first.z * second.z
    return if (cosine.isFinite()) acos(cosine.coerceIn(-1f, 1f)).coerceIn(0f, 1.5f) else 0f
}

internal fun between(from: Vector3, to: Vector3): Quat {
    val fromSize = sqrt(from.x * from.x + from.y * from.y + from.z * from.z)
    val toSize = sqrt(to.x * to.x + to.y * to.y + to.z * to.z)
    if (fromSize < 0.0001f || toSize < 0.0001f) return Quat()
    val a = Vector3(from.x / fromSize, from.y / fromSize, from.z / fromSize)
    val b = Vector3(to.x / toSize, to.y / toSize, to.z / toSize)
    val dot = a.x * b.x + a.y * b.y + a.z * b.z
    if (dot < -0.9999f) {
        val axis = if (abs(a.x) < 0.9f) Vector3(0f, a.z, -a.y) else Vector3(a.y, -a.x, 0f)
        val unit = axis.normalize()
        return Quat(unit.x, unit.y, unit.z, 0f)
    }
    return Quat(a.y * b.z - a.z * b.y, a.z * b.x - a.x * b.z, a.x * b.y - a.y * b.x, 1f + dot).normalize()
}
