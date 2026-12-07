package com.pspl.spatiallive.content

import android.opengl.Matrix
import org.json.JSONArray
import org.json.JSONObject

internal const val flatJointPrefix = "pspl_flat_joint_"

internal fun gltfNodeParents(nodes: JSONArray): IntArray {
    val parents = IntArray(nodes.length()) { -1 }
    for (index in parents.indices) {
        val children = nodes.optJSONObject(index)?.optJSONArray("children") ?: continue
        for (child in 0 until children.length()) {
            val childNode = children.getInt(child)
            require(childNode in parents.indices && parents[childNode] == -1) { "VRM 骨骼层级无效。" }
            parents[childNode] = index
        }
    }
    return parents
}

// Move the skin joints under one identity root without changing their bind-space matrices.
// The renderer can then write shoulder, elbow and wrist poses independently on the same skin.
internal fun flattenLimbSkin(root: JSONObject, layout: VrmLayout, side: String) {
    val nodes = root.getJSONArray("nodes")
    val skins = root.getJSONArray("skins")
    val scenes = root.getJSONArray("scenes")
    val usedSkins = layout.parents.indices.mapNotNull { index ->
        val node = nodes.getJSONObject(index)
        if (node.has("mesh")) node.optInt("skin", -1).takeIf { it >= 0 } else null
    }.toSet()
    val matrices = arrayOfNulls<FloatArray>(layout.parents.size)
    val visiting = BooleanArray(layout.parents.size)
    fun global(index: Int): FloatArray {
        matrices[index]?.let { return it }
        check(!visiting[index]) { "VRM 骨骼层级存在循环。" }
        visiting[index] = true
        val local = localMatrix(nodes.getJSONObject(index))
        val parent = layout.parents[index]
        val value = if (parent < 0) local else FloatArray(16).also {
            Matrix.multiplyMM(it, 0, global(parent), 0, local, 0)
        }
        visiting[index] = false
        matrices[index] = value
        return value
    }

    val flatRoot = nodes.length()
    val children = JSONArray()
    nodes.put(JSONObject().put("name", "pspl_${side}_skin_root").put("children", children))
    val copies = mutableMapOf<Int, Int>()
    for (skinIndex in usedSkins) {
        val skin = skins.getJSONObject(skinIndex)
        val joints = skin.getJSONArray("joints")
        val flatJoints = JSONArray()
        for (jointIndex in 0 until joints.length()) {
            val source = joints.getInt(jointIndex)
            val duplicate = copies.getOrPut(source) {
                val index = nodes.length()
                nodes.put(JSONObject().put("name", "$flatJointPrefix$source")
                    .put("matrix", JSONArray(global(source).toList())))
                children.put(index)
                index
            }
            flatJoints.put(duplicate)
        }
        skin.put("joints", flatJoints).put("skeleton", flatRoot)
    }
    for (index in 0 until scenes.length()) scenes.getJSONObject(index).getJSONArray("nodes").put(flatRoot)
    root.remove("animations")
}

private fun localMatrix(node: JSONObject): FloatArray {
    val matrix = node.optJSONArray("matrix")
    if (matrix != null) return FloatArray(16) { matrix.getDouble(it).toFloat() }
    val scale = node.optJSONArray("scale")
    val offset = node.optJSONArray("translation")
    val q = node.optJSONArray("rotation")
    val x = q?.getDouble(0)?.toFloat() ?: 0f
    val y = q?.getDouble(1)?.toFloat() ?: 0f
    val z = q?.getDouble(2)?.toFloat() ?: 0f
    val w = q?.getDouble(3)?.toFloat() ?: 1f
    val sx = scale?.getDouble(0)?.toFloat() ?: 1f
    val sy = scale?.getDouble(1)?.toFloat() ?: 1f
    val sz = scale?.getDouble(2)?.toFloat() ?: 1f
    return floatArrayOf(
        sx * (1f - 2f * (y * y + z * z)), sx * 2f * (x * y + w * z), sx * 2f * (x * z - w * y), 0f,
        sy * 2f * (x * y - w * z), sy * (1f - 2f * (x * x + z * z)), sy * 2f * (y * z + w * x), 0f,
        sz * 2f * (x * z + w * y), sz * 2f * (y * z - w * x), sz * (1f - 2f * (x * x + y * y)), 0f,
        offset?.getDouble(0)?.toFloat() ?: 0f, offset?.getDouble(1)?.toFloat() ?: 0f,
        offset?.getDouble(2)?.toFloat() ?: 0f, 1f,
    )
}
