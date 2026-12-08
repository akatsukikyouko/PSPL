package com.pspl.spatiallive.content

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

internal data class VrmMorphBinding(
    val meshNames: Set<String>,
    val targetName: String?,
    val targetIndex: Int,
    val expression: String,
    val scale: Float = 1f,
)

private val liveExpressions = setOf("blink", "blinkleft", "blinkright", "aa", "happy")
private val leftSuffix = Regex("_l$", RegexOption.IGNORE_CASE)
private val rightSuffix = Regex("_r$", RegexOption.IGNORE_CASE)

internal fun readVrmMorphBindings(scene: JSONObject, nodes: JSONArray, extensions: JSONObject): List<VrmMorphBinding> {
    val meshes = scene.optJSONArray("meshes") ?: return emptyList()
    fun morph(
        node: JSONObject?,
        meshIndex: Int,
        binding: JSONObject,
        expression: String,
        divisor: Double,
    ): VrmMorphBinding? {
        val mesh = meshes.optJSONObject(meshIndex) ?: return null
        val index = binding.optInt("index", -1)
        val targets = mesh.optJSONArray("primitives")?.optJSONObject(0)?.optJSONArray("targets") ?: return null
        if (index !in 0 until targets.length()) return null
        val names = setOfNotNull(node?.optString("name"), mesh.optString("name")).filter(String::isNotBlank).toSet()
        val target = mesh.optJSONObject("extras")?.optJSONArray("targetNames")
            ?.optString(index)?.takeIf(String::isNotBlank)
        val scale = (binding.optDouble("weight", divisor) / divisor).toFloat()
        if (!scale.isFinite()) return null
        return VrmMorphBinding(names, target, index, expression, scale.coerceIn(0f, 1f))
    }

    val versionOne = extensions.optJSONObject("VRMC_vrm")?.optJSONObject("expressions")?.optJSONObject("preset")
    val versionZero = extensions.optJSONObject("VRM")?.optJSONObject("blendShapeMaster")?.optJSONArray("blendShapeGroups")
    return buildList {
        if (versionOne != null) {
            for (expression in versionOne.keys()) {
                val name = expression.lowercase(Locale.ROOT)
                if (name !in liveExpressions) continue
                val binds = versionOne.optJSONObject(expression)?.optJSONArray("morphTargetBinds") ?: continue
                for (index in 0 until binds.length()) {
                    val bind = binds.optJSONObject(index) ?: continue
                    val node = nodes.optJSONObject(bind.optInt("node", -1)) ?: continue
                    morph(node, node.optInt("mesh", -1), bind, name, 1.0)?.let { add(it) }
                }
            }
        } else if (versionZero != null) {
            val nodesByMesh = (0 until nodes.length()).mapNotNull(nodes::optJSONObject)
                .groupBy { it.optInt("mesh", -1) }
            for (index in 0 until versionZero.length()) {
                val group = versionZero.optJSONObject(index) ?: continue
                val expression = when (val name = group.optString("presetName").lowercase(Locale.ROOT)) {
                    "a" -> "aa"
                    "joy" -> "happy"
                    else -> name
                }
                if (expression !in liveExpressions) continue
                val binds = group.optJSONArray("binds") ?: continue
                for (bindIndex in 0 until binds.length()) {
                    val bind = binds.optJSONObject(bindIndex) ?: continue
                    val mesh = bind.optInt("mesh", -1)
                    val node = nodesByMesh[mesh]?.singleOrNull()
                    morph(node, mesh, bind, expression, 100.0)?.let { add(it) }
                }
            }
        }
    }
}

internal fun vrmMorphWeights(
    meshName: String,
    shapeNames: List<String>,
    bindings: List<VrmMorphBinding>,
): List<VrmMorphDriver> {
    val local = bindings.filter { binding ->
        binding.meshNames.any { meshName == it || meshName.endsWith("/$it") }
    }
    val named = if (local.isEmpty()) bindings else local
    return shapeNames.mapIndexed { index, target ->
        val matches = named.filter { it.targetName?.equals(target, ignoreCase = true) == true }
        val byIndex = local.filter { it.targetName == null && it.targetIndex == index }
        val matched = matches.ifEmpty { byIndex }
        if (matched.isEmpty()) {
            val fallback = target.removePrefix("VRM.").replace(leftSuffix, "Left").replace(rightSuffix, "Right")
            VrmMorphDriver(listOf(fallback to 1f), declared = false)
        } else {
            VrmMorphDriver(matched.map { it.expression to it.scale }, declared = true)
        }
    }
}

internal data class VrmMorphDriver(val weights: List<Pair<String, Float>>, val declared: Boolean) {
    val isDeclaredEyelid = declared && weights.any { it.first.startsWith("blink") }

    fun weight(frame: Map<String, Float>): Float = weights.maxOfOrNull { (name, scale) ->
        val value = when (name.lowercase(Locale.ROOT)) {
            "blink" -> maxOf(frame["eyeBlinkLeft"] ?: 0f, frame["eyeBlinkRight"] ?: 0f)
            "blinkleft" -> frame["eyeBlinkLeft"] ?: 0f
            "blinkright" -> frame["eyeBlinkRight"] ?: 0f
            "a", "aa" -> frame["jawOpen"] ?: 0f
            "joy", "happy" -> ((frame["mouthSmileLeft"] ?: 0f) + (frame["mouthSmileRight"] ?: 0f)) / 2f
            else -> frame[name] ?: frame.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value ?: 0f
        }
        value * scale
    } ?: 0f
}
