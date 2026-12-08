package com.pspl.spatiallive.content

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

internal data class VrmHandMeshes(val layout: VrmLayout, val left: File, val right: File)

internal suspend fun prepareVrmHandMeshes(context: Context, model: File?, builtIn: BuiltInVrm?): VrmHandMeshes {
    val cache = File(context.cacheDir, "vrm-hands")
    check(cache.isDirectory || cache.mkdirs()) { "无法创建 VRM 手部缓存。" }
    val source = model ?: stageVrmSample(context, cache, checkNotNull(builtIn))
    val layout = source.inputStream().buffered().use { it.readVrmLayout() }
        ?: error("第一人称手需要带人体骨骼的 VRM 模型。")
    val prefix = "${source.name}-${source.length()}-${source.lastModified()}-continuous-v1"
    val native = prepareNativeVrm(context, source)
    fun limb(side: String): File {
        val target = File(cache, "$prefix-$side.glb")
        if (!target.isFile) writeLimbMesh(native, layout, side, target)
        return target
    }
    return VrmHandMeshes(layout, limb("left"), limb("right"))
}

private fun stageVrmSample(context: Context, cache: File, builtIn: BuiltInVrm): File =
    File(cache, "bundled-v2-${builtIn.name}.vrm").also { sample ->
        if (!sample.isFile) {
            val temporary = File.createTempFile("sample-", ".vrm", cache)
            try {
                context.assets.open(builtIn.asset).use { input ->
                    temporary.outputStream().use { input.copyTo(it) }
                }
                check(temporary.renameTo(sample)) { "无法读取内置 VRM。" }
            } finally {
                temporary.delete()
            }
        }
    }

private fun writeLimbMesh(source: File, layout: VrmLayout, side: String, target: File) {
    val glb = readEmbeddedGlb(source) ?: error("无法读取 VRM 网格。")
    val root = glb.json
    val nodes = root.getJSONArray("nodes")
    val meshes = root.getJSONArray("meshes")
    val skins = root.getJSONArray("skins")
    val buffer = root.getJSONArray("buffers").getJSONObject(0)
    check(!buffer.has("uri")) { "VRM 手部需要内嵌网格。" }
    val otherBones = layout.boneNodes.filterKeys { !it.startsWith(side) }.values.toSet()
    val selected = mutableSetOf<Int>()
    fun includeArm(index: Int) {
        if (index in otherBones || !selected.add(index)) return
        val children = nodes.optJSONObject(index)?.optJSONArray("children") ?: return
        for (childIndex in 0 until children.length()) {
            includeArm(children.getInt(childIndex))
        }
    }
    val upperArm = layout.boneNodes[side + "UpperArm"] ?: error("VRM 缺少 $side 上臂骨骼。")
    includeArm(upperArm)
    val views = root.getJSONArray("bufferViews")
    val accessors = root.getJSONArray("accessors")
    val handMeshes = JSONArray()
    val indices = File.createTempFile("hand-indices-", ".bin", target.parentFile)
    val temporary = File.createTempFile("hand-", ".glb", target.parentFile)
    var bytesWritten = 0L
    try {
        indices.outputStream().buffered().use { output ->
            RandomAccessFile(source, "r").use { file ->
                for (index in 0 until nodes.length()) {
                    val node = nodes.getJSONObject(index)
                    val mesh = meshes.optJSONObject(node.optInt("mesh", -1)) ?: continue
                    node.remove("mesh")
                    val joints = skins.optJSONObject(node.optInt("skin", -1))?.optJSONArray("joints") ?: continue
                    val handJoints = BooleanArray(joints.length()) { joints.getInt(it) in selected }
                    if (handJoints.none { it }) continue
                    val primitives = mesh.getJSONArray("primitives")
                    val handPrimitives = JSONArray()
                    for (primitiveIndex in 0 until primitives.length()) {
                        val primitive = primitives.getJSONObject(primitiveIndex)
                        val triangles = limbTriangles(primitive, handJoints, accessors, views, file, glb)
                        if (!triangles.hasRemaining()) continue
                        val length = triangles.remaining()
                        views.put(JSONObject().put("buffer", 0).put("target", 34963)
                            .put("byteOffset", glb.binaryLength + bytesWritten).put("byteLength", length))
                        accessors.put(JSONObject().put("bufferView", views.length() - 1).put("componentType", 5125)
                            .put("count", length / 4).put("type", "SCALAR"))
                        handPrimitives.put(JSONObject(primitive.toString()).put("indices", accessors.length() - 1))
                        output.write(triangles.array(), 0, length)
                        bytesWritten += length
                    }
                    if (handPrimitives.length() == 0) continue
                    node.put("mesh", handMeshes.length())
                    handMeshes.put(JSONObject(mesh.toString()).put("primitives", handPrimitives))
                }
            }
        }
        check(bytesWritten > 0) { "此 VRM 没有可用的手臂蒙皮网格。" }
        root.put("meshes", handMeshes)
        flattenLimbSkin(root, layout, side)
        val end = glb.binaryLength + bytesWritten
        buffer.put("byteLength", end)
        writePreparedGlb(source, glb, temporary, listOf(indices), end)
        check(temporary.renameTo(target)) { "无法保存 VRM 手部网格。" }
    } finally {
        indices.delete()
        temporary.delete()
    }
}

private fun limbTriangles(
    primitive: JSONObject, handJoints: BooleanArray, accessors: JSONArray, views: JSONArray,
    file: RandomAccessFile, glb: EmbeddedGlb,
): ByteBuffer {
    val empty = ByteBuffer.allocate(0)
    if (primitive.optInt("mode", 4) != 4) return empty
    val attributes = primitive.getJSONObject("attributes")
    fun read(index: Int, width: Int) =
        accessors.optJSONObject(index)?.let { MeshAccessor.read(it, views, file, glb, width) }
    val joints = read(attributes.optInt("JOINTS_0", -1), 4) ?: return empty
    val weights = read(attributes.optInt("WEIGHTS_0", -1), 4) ?: return empty
    if (joints.count != weights.count || (joints.type != 5121 && joints.type != 5123)) return empty
    val handVertices = BooleanArray(joints.count) { vertex ->
        var influence = 0f
        for (component in 0..3) {
            val joint = joints.index(vertex, component)
            if (handJoints.getOrNull(joint) == true) influence += weights.weight(vertex, component)
        }
        influence >= 0.5f
    }
    val indexed = primitive.has("indices")
    val indices = read(primitive.optInt("indices", -1), 1)
    if (indexed && indices == null) return empty
    val count = indices?.count ?: joints.count
    val output = ByteBuffer.allocate(Math.multiplyExact(count, 4)).order(ByteOrder.LITTLE_ENDIAN)
    for (index in 0..count - 3 step 3) {
        val a = indices?.index(index, 0) ?: index
        val b = indices?.index(index + 1, 0) ?: (index + 1)
        val c = indices?.index(index + 2, 0) ?: (index + 2)
        if (a !in handVertices.indices || b !in handVertices.indices || c !in handVertices.indices) continue
        val include = (handVertices[a] && handVertices[b]) || (handVertices[a] && handVertices[c]) ||
            (handVertices[b] && handVertices[c])
        if (include) output.putInt(a).putInt(b).putInt(c)
    }
    output.flip()
    return output
}

private class MeshAccessor(
    private val data: ByteBuffer, val count: Int, val type: Int,
    private val stride: Int, private val componentSize: Int,
) {
    fun index(row: Int, component: Int): Int {
        val offset = row * stride + component * componentSize
        return when (type) {
            5121 -> data.get(offset).toInt() and 0xff
            5123 -> data.getShort(offset).toInt() and 0xffff
            5125 -> data.getInt(offset)
            else -> -1
        }
    }

    fun weight(row: Int, component: Int): Float = when (type) {
        5126 -> data.getFloat(row * stride + component * componentSize)
        5121 -> index(row, component) / 255f
        5123 -> index(row, component) / 65535f
        else -> 0f
    }

    companion object {
        fun read(accessor: JSONObject, views: JSONArray, file: RandomAccessFile, glb: EmbeddedGlb, width: Int): MeshAccessor? {
            if (accessor.has("sparse") || accessor.optString("type") != (if (width == 1) "SCALAR" else "VEC4")) return null
            val view = views.optJSONObject(accessor.optInt("bufferView", -1)) ?: return null
            if (view.optInt("buffer", -1) != 0) return null
            val type = accessor.optInt("componentType")
            val component = when (type) {
                5121 -> 1
                5123 -> 2
                5125, 5126 -> 4
                else -> return null
            }
            val packed = width * component
            val stride = view.optInt("byteStride", packed)
            val count = accessor.optInt("count")
            val viewOffset = view.optLong("byteOffset")
            val offset = accessor.optLong("byteOffset")
            if (count <= 0 || stride < packed || viewOffset < 0 || offset < 0) return null
            val length = (count - 1L) * stride + packed
            if (length > view.optLong("byteLength") - offset || length > glb.binaryLength.toLong() - viewOffset - offset) return null
            file.seek(glb.binaryOffset + viewOffset + offset)
            val bytes = ByteArray(length.toInt()).also(file::readFully)
            return MeshAccessor(ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN), count, type, stride, component)
        }
    }
}
