package com.pspl.spatiallive.content

import android.content.res.AssetFileDescriptor
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.pico.spatial.core.ecs.DirectionalLightComponent
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.ModelFormat
import com.pico.spatial.core.ecs.TransformComponent
import com.pico.spatial.core.ecs.event.AnimationEvents
import com.pico.spatial.core.lifecycle.Cancellable
import com.pico.spatial.core.math.Color4
import com.pico.spatial.core.math.Quat
import com.pico.spatial.core.math.Transform
import com.pico.spatial.core.math.Vector3
import com.pico.spatial.tracking.hand.HandJoint.Index
import com.pico.spatial.tracking.hand.HandPose
import com.pico.spatial.tracking.body.BodyJoint
import com.pico.spatial.tracking.hmd.HMDPose
import com.pico.spatial.ui.foundation.content.SpatialView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

@Composable
internal fun FirstPersonVrmHands(state: StudioState, onStatus: (String) -> Unit) {
    val context = LocalContext.current
    val source = state.selectedModel
    val scene = remember { Entity() }
    var frames by remember { mutableStateOf<Cancellable?>(null) }
    DisposableEffect(scene) {
        onDispose {
            frames?.cancel()
            scene.destroy()
        }
    }
    SpatialView(
        modifier = Modifier.size(1.dp),
        initial = { content, _ ->
            try {
                val files = withContext(Dispatchers.IO) { prepareVrmHandMeshes(context, source, state.builtInVrm) }
                content.addEntity(scene)
                val left = WorldVrmHand(scene, loadMesh(files.left), files.layout, "left")
                val right = WorldVrmHand(scene, loadMesh(files.right), files.layout, "right")
                scene.addChild(Entity().apply {
                    components.set(DirectionalLightComponent(Color4.WHITE, 20000f))
                    components.set(TransformComponent().apply {
                        setQuaternion(Quat(Vector3(1f, 0f, 0f), -0.8f))
                    })
                })
                val ready = "VRM 双臂已载入"
                check(left.isBound && right.isBound) { "VRM 手臂网格无法绑定肩、肘和指节。" }
                val runtime = checkNotNull(scene.scene) { "无法启动 VRM 手部动画。" }
                var status = ready
                frames = runtime.subscribe(AnimationEvents.PostSystemUpdate::class.java) {
                    val hands = state.liveHands
                    val body = state.liveBody?.bodyPose?.bodyJoints.orEmpty()
                    val leftAccepted = left.update(hands?.left, hands?.head, body)
                    val rightAccepted = right.update(hands?.right, hands?.head, body)
                    val current = if (leftAccepted && rightAccepted) ready else "PICO 未接受 VRM 骨骼更新"
                    if (current != status) {
                        status = current
                        onStatus(status)
                    }
                }
                Log.i("PSPLVrmHands", "Continuous skin bound for both arms")
                onStatus(ready)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Log.w("PSPLVrmHands", "Could not bind continuous arm skin", error)
                onStatus(error.message ?: "VRM 手部加载失败")
            } catch (_: OutOfMemoryError) {
                onStatus("VRM 模型过大，无法载入第一人称手部。")
            }
        },
    )
}

private suspend fun loadMesh(file: File): Entity {
    val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    return AssetFileDescriptor(descriptor, 0, file.length()).use { Entity.loadSuspend(it, ModelFormat.GLTF) }
}

private class WorldVrmHand(private val scene: Entity, model: Entity, layout: VrmLayout, private val side: String) {
    private val anchor = Entity()
    private val transform = TransformComponent()
    private val rig: VrmLimbRig
    private var fittedScale: Float? = null
    val isBound get() = rig.drivenJoints > 0 && rig.armJoints == 2

    init {
        val offset = Entity()
        offset.addChild(model)
        anchor.components.set(transform)
        anchor.addChild(offset)
        scene.addChild(anchor)
        rig = VrmLimbRig(model, offset, layout, side)
        offset.components.set(TransformComponent().setPosition(Vector3.ZERO - rig.wristPosition))
        anchor.enabled = false
    }

    fun update(hand: HandPose?, head: HMDPose?, body: List<BodyJoint>): Boolean {
        if (hand == null || head == null) {
            anchor.enabled = false
            return true
        }
        val wrist = hand[Index.WRIST].position
        val forward = hand[Index.MIDDLE_PROXIMAL].position - wrist
        val across = hand[Index.INDEX_PROXIMAL].position - hand[Index.LITTLE_PROXIMAL].position
        if (forward.length() < 0.001f || across.length() < 0.001f) {
            anchor.enabled = false
            return true
        }
        val point = between(rig.palmForward, forward)
        val direction = forward.normalize()
        val turned = point.rotateVector(rig.palmAcross)
        val a = turned - direction * Vector3.dot(turned, direction)
        val b = across - direction * Vector3.dot(across, direction)
        val rotation = (between(a, b) * point).normalize()
        val measuredScale = (forward.length() / rig.palmForward.length().coerceAtLeast(0.001f)).coerceIn(0.55f, 1.5f)
        val scale = fittedScale?.let { it + (measuredScale - it) * 0.07f } ?: measuredScale
        fittedScale = scale
        val local = scene.convertTransformFrom(Transform(wrist, rotation, Vector3(1f)), null)
        transform.setPosition(local.position).setQuaternion(local.quaternion).setScaleVector(local.scale * scale)
        anchor.enabled = true
        val left = side == "left"
        val arm = trackedArm(body, left) ?: estimateArm(head, wrist, left, rig.upperLength * scale, rig.lowerLength * scale)
        return rig.apply(hand, rotation.conjugate(), arm, wrist, scale)
    }
}
