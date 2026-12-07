package com.pspl.spatiallive.content

import android.graphics.Color
import android.util.Log
import android.webkit.ConsoleMessage
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.pico.spatial.core.math.Quat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.IOException

internal data class VrmSpringModel(val gltf: JSONObject, val nodeNames: List<String?>)

/** The original node indices and spring extensions, without meshes, textures, or buffers. */
internal fun readSpringModel(scene: JSONObject, nodes: JSONArray, parents: IntArray): VrmSpringModel? {
    val extensions = scene.optJSONObject("extensions") ?: return null
    val spring = extensions.optJSONObject("VRMC_springBone")
    val secondary = extensions.optJSONObject("VRM")?.optJSONObject("secondaryAnimation")
    if ((spring?.optJSONArray("springs")?.length() ?: 0) == 0 &&
        (secondary?.optJSONArray("boneGroups")?.length() ?: 0) == 0
    ) return null

    val used = JSONArray()
    val proxyExtensions = JSONObject()
    if (spring != null) {
        used.put("VRMC_springBone")
        proxyExtensions.put("VRMC_springBone", spring)
    }
    if (secondary != null) {
        used.put("VRM")
        proxyExtensions.put("VRM", JSONObject().put("secondaryAnimation", secondary))
    }
    val proxyNodes = JSONArray()
    val names = List(nodes.length()) { index ->
        val node = nodes.optJSONObject(index)
        val copy = JSONObject()
        for (field in listOf("children", "matrix", "translation", "rotation", "scale")) {
            node?.optJSONArray(field)?.let { copy.put(field, it) }
        }
        proxyNodes.put(copy)
        node?.optString("name")?.takeIf(String::isNotBlank)
    }
    val roots = scene.optJSONArray("scenes")
        ?.optJSONObject(scene.optInt("scene", 0))?.optJSONArray("nodes")
        ?: JSONArray(parents.indices.filter { parents[it] < 0 })
    return VrmSpringModel(
        JSONObject()
            .put("asset", JSONObject().put("version", "2.0"))
            .put("scene", 0)
            .put("scenes", JSONArray().put(JSONObject().put("nodes", roots)))
            .put("nodes", proxyNodes)
            .put("extensionsUsed", used)
            .put("extensions", proxyExtensions),
        names,
    )
}

private const val springHost = "pspl-spring.local"
private val springModules = setOf(
    "vrm-springs.mjs",
    "vrm-spring-clock.mjs",
    "vrm-spring-pose.mjs",
    "vendor/three.module.js",
    "vendor/three.core.js",
    "vendor/three-vrm.js",
    "vendor/loaders/GLTFLoader.js",
    "vendor/utils/BufferGeometryUtils.js",
)

private val springPage = """
    <!doctype html>
    <script type="importmap">
    {"imports":{"three":"/vendor/three.module.js","@pixiv/three-vrm":"/vendor/three-vrm.js",
      "three/addons/loaders/GLTFLoader.js":"/vendor/loaders/GLTFLoader.js"}}
    </script>
    <script type="module">
    try {
      const { loadSpringRig } = await import('/vrm-springs.mjs');
      globalThis.psplStartSprings = async (model, legacy) => {
        try {
          const rig = await loadSpringRig(model, legacy);
          globalThis.psplStepSprings = (pose, elapsed, yaw) => JSON.stringify(rig.update(pose, elapsed, yaw));
          globalThis.psplSpringStatus = 'ready:' + rig.jointCount;
        } catch (error) { globalThis.psplSpringStatus = 'error:' + error.message; }
      };
      globalThis.psplSpringStatus = 'loaded';
    } catch (error) { globalThis.psplSpringStatus = 'error:' + error.message; }
    </script>
""".trimIndent()

/** Runs Three-VRM's spring manager locally. SpatialView continues to render the skinned model. */
@Composable
internal fun VrmSpringRuntime(rig: AvatarRig, readYaw: () -> Float) {
    val model = rig.layout.springModel ?: return
    var view by remember(rig) { mutableStateOf<WebView?>(null) }
    var rendererAvailable by remember(rig) { mutableStateOf(true) }
    if (rendererAvailable) AndroidView(
        factory = { context ->
            WebView(context).apply {
                setBackgroundColor(Color.TRANSPARENT)
                settings.javaScriptEnabled = true
                settings.allowFileAccess = false
                settings.allowContentAccess = false
                webChromeClient = object : WebChromeClient() {
                    override fun onConsoleMessage(message: ConsoleMessage): Boolean {
                        if (message.messageLevel() == ConsoleMessage.MessageLevel.ERROR) {
                            Log.w("PSPLSpring", message.message())
                        }
                        return true
                    }
                }
                webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true

                    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
                        val uri = request.url
                        val path = uri.path?.removePrefix("/")
                        if (uri.scheme == "https" && uri.host == springHost && path != null) {
                            if (path == "spring.html") {
                                return WebResourceResponse("text/html", "UTF-8", springPage.byteInputStream())
                            }
                            if (path in springModules) try {
                                return WebResourceResponse("text/javascript", "UTF-8", context.assets.open(path))
                            } catch (_: IOException) {
                                Log.w("PSPLSpring", "Missing asset $path")
                            }
                        }
                        return WebResourceResponse("text/plain", "UTF-8", 404, "Not Found",
                            emptyMap(), ByteArrayInputStream(byteArrayOf()))
                    }

                    override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                        rendererAvailable = false
                        Log.w("PSPLSpring", "WebView renderer exited")
                        return true
                    }
                }
                loadUrl("https://$springHost/spring.html")
                view = this
            }
        },
        modifier = Modifier.size(1.dp),
        onRelease = { oldView ->
            if (view === oldView) view = null
            oldView.destroy()
        },
    )
    LaunchedEffect(view) {
        view?.let { driveVrmSprings(it, rig, model, readYaw) }
    }
}

private suspend fun driveVrmSprings(view: WebView, rig: AvatarRig, model: VrmSpringModel, readYaw: () -> Float) {
    var phase = "module load"
    try {
        suspend fun awaitStatus(prefix: String): String = withTimeout(10_000) {
            var status = view.evaluateAvatarScript("globalThis.psplSpringStatus")
            while (status?.startsWith(prefix) != true) {
                check(status?.startsWith("error:") != true) { status.orEmpty() }
                delay(50)
                status = view.evaluateAvatarScript("globalThis.psplSpringStatus")
            }
            status
        }

        awaitStatus("loaded")
        phase = "model load"
        view.evaluateJavascript("globalThis.psplStartSprings(${model.gltf}, ${rig.layout.legacy})", null)
        val ready = awaitStatus("ready:")
        Log.i("PSPLSpring", "Three-VRM joints=${ready.substringAfter(':')}")
        if (ready == "ready:0") return

        phase = "frame update"
        var previous = withFrameNanos { it }
        while (currentCoroutineContext().isActive) {
            val now = withFrameNanos { it }
            val elapsed = (now - previous) / 1_000_000_000.0
            previous = now
            val pose = JSONArray()
            for ((index, rotation) in rig.springPose) {
                pose.put(JSONArray().put(index).put(JSONArray(listOf(rotation.x, rotation.y, rotation.z, rotation.w))))
            }
            val yaw = readYaw().takeIf(Float::isFinite) ?: 0f
            val result = withTimeout(3_000) {
                view.evaluateAvatarScript("globalThis.psplStepSprings($pose, $elapsed, $yaw)")
            } ?: continue
            val joints = JSONArray(result)
            rig.springDeltas = buildMap {
                for (i in 0 until joints.length()) {
                    val joint = joints.getJSONArray(i)
                    val x = joint.optDouble(1).toFloat()
                    val y = joint.optDouble(2).toFloat()
                    val z = joint.optDouble(3).toFloat()
                    val w = joint.optDouble(4).toFloat()
                    if (x.isFinite() && y.isFinite() && z.isFinite() && w.isFinite()) {
                        put(joint.getInt(0), Quat(x, y, z, w))
                    }
                }
            }
        }
    } catch (error: Exception) {
        if (error is CancellationException && !currentCoroutineContext().isActive) throw error
        Log.w("PSPLSpring", "Three-VRM spring renderer stopped during $phase", error)
    }
}
