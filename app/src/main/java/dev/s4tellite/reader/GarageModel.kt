package dev.s4tellite.reader

import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder

// The bundled Blender export uses tightly packed float attributes and unsigned short indices.
// All offsets refer to the original GLB, so the GPU and PNG decoder can share the same bytes.
internal class GarageModel private constructor(val parts: List<Part>, val images: List<Image>) {
    class Image(val offset: Int, val length: Int)

    class Material(
        val name: String, val color: FloatArray, val emissive: FloatArray,
        val metallic: Float, val roughness: Float, val doubleSided: Boolean, val blend: Boolean,
        val colorMap: Int, val normalMap: Int
    )

    class Part(
        val position: Int, val normal: Int, val uv: Int, val tangent: Int,
        val indices: Int, val count: Int, val translation: FloatArray, val material: Material
    )

    companion object {
        fun parse(bytes: ByteArray): GarageModel {
            val data = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            require(bytes.size >= 28 && data.int == 0x46546c67 && data.int == 2 && data.int == bytes.size)
            val jsonSize = data.int
            require(jsonSize in 1..bytes.size - 28 && jsonSize % 4 == 0 && data.int == 0x4e4f534a)
            val root = JSONObject(String(bytes, 20, jsonSize, Charsets.UTF_8))
            root.only("asset", "scene", "scenes", "nodes", "meshes", "materials", "textures", "images",
                "samplers", "accessors", "bufferViews", "buffers")
            require(root.getJSONObject("asset").getString("version") == "2.0")
            val binary = 28 + jsonSize
            val buffer = root.getJSONArray("buffers").objects { it.only("byteLength") }.single()
            require(data.getInt(binary - 4) == 0x004e4942 && data.getInt(binary - 8) == bytes.size - binary)
            require(buffer.getInt("byteLength") == bytes.size - binary)

            val views = root.getJSONArray("bufferViews")
            fun offset(view: JSONObject, target: Int): Int {
                view.only("buffer", "byteLength", "byteOffset", "target")
                val start = view.getInt("byteOffset")
                val length = view.getInt("byteLength")
                require(view.getInt("buffer") == 0 && view.optInt("target", 0) == target)
                require(start >= 0 && start % 4 == 0 && length in 1..bytes.size - binary - start)
                return binary + start
            }

            val images = root.getJSONArray("images").objects { image ->
                image.only("name", "mimeType", "bufferView")
                require(image.getString("mimeType") == "image/png")
                val view = views.getJSONObject(image.getInt("bufferView"))
                val start = offset(view, 0)
                val length = view.getInt("byteLength")
                require(length >= 8 && data.getInt(start) == 0x474e5089 && data.getInt(start + 4) == 0x0a1a0a0d)
                Image(start, length)
            }
            val sampler = root.getJSONArray("samplers").objects { it.only("minFilter", "magFilter") }.single()
            require(sampler.getInt("magFilter") == 9729 && sampler.getInt("minFilter") == 9987)
            val textures = root.getJSONArray("textures").objects {
                it.only("source", "sampler")
                require(it.getInt("sampler") == 0)
                it.getInt("source").also { source -> require(source in images.indices) }
            }
            fun mapIndex(owner: JSONObject, name: String): Int {
                if (!owner.has(name)) return -1
                val texture = owner.getJSONObject(name).only("index")
                return textures[texture.getInt("index")]
            }
            val materials = root.getJSONArray("materials").objects {
                it.only("name", "pbrMetallicRoughness", "emissiveFactor", "doubleSided", "alphaMode", "normalTexture")
                val pbr = it.getJSONObject("pbrMetallicRoughness").only(
                    "baseColorFactor", "metallicFactor", "roughnessFactor", "baseColorTexture")
                val mode = it.optString("alphaMode", "OPAQUE")
                require(mode == "OPAQUE" || mode == "BLEND")
                Material(it.getString("name"), pbr.vector("baseColorFactor", 4, 1f), it.vector("emissiveFactor", 3),
                    pbr.getDouble("metallicFactor").toFloat(), pbr.getDouble("roughnessFactor").toFloat(),
                    it.optBoolean("doubleSided"), mode == "BLEND",
                    mapIndex(pbr, "baseColorTexture"), mapIndex(it, "normalTexture"))
            }

            val accessors = root.getJSONArray("accessors")
            fun stream(index: Int, width: Int, count: Int): Int {
                val a = accessors.getJSONObject(index).only("type", "componentType", "count", "bufferView", "min", "max")
                val indices = width == 1
                require(a.getString("type") == (if (indices) "SCALAR" else "VEC$width"))
                require(a.getInt("componentType") == (if (indices) 5123 else 5126) && a.getInt("count") == count)
                val view = views.getJSONObject(a.getInt("bufferView"))
                require(view.getInt("byteLength").toLong() == count * (if (indices) 2L else width * 4L))
                return offset(view, if (indices) 34963 else 34962)
            }

            val parts = mutableListOf<Part>()
            val meshes = root.getJSONArray("meshes")
            fun addMesh(index: Int, translation: FloatArray) {
                val mesh = meshes.getJSONObject(index).only("name", "primitives")
                val draws = mesh.getJSONArray("primitives")
                repeat(draws.length()) { i ->
                    val draw = draws.getJSONObject(i).only("attributes", "material", "indices", "mode")
                    require(draw.optInt("mode", 4) == 4)
                    val m = materials[draw.getInt("material")]
                    val attrs = draw.getJSONObject("attributes").only("POSITION", "NORMAL", "TEXCOORD_0", "TANGENT")
                    val vertices = accessors.getJSONObject(attrs.getInt("POSITION")).getInt("count")
                    fun attr(name: String, width: Int) = stream(attrs.getInt(name), width, vertices)
                    val uv = if (attrs.has("TEXCOORD_0")) attr("TEXCOORD_0", 2) else -1
                    val tangent = if (attrs.has("TANGENT")) attr("TANGENT", 4) else -1
                    require(m.colorMap < 0 || uv >= 0)
                    require(m.normalMap < 0 || (uv >= 0 && tangent >= 0))
                    val indices = draw.getInt("indices")
                    val count = accessors.getJSONObject(indices).getInt("count")
                    require(count % 3 == 0)
                    val start = stream(indices, 1, count)
                    repeat(count) { require((data.getShort(start + it * 2).toInt() and 0xffff) < vertices) }
                    parts.add(Part(attr("POSITION", 3), attr("NORMAL", 3), uv, tangent, start, count, translation, m))
                }
            }

            val nodes = root.getJSONArray("nodes")
            val seen = BooleanArray(nodes.length())
            fun visit(children: JSONArray, parent: FloatArray) {
                repeat(children.length()) { i ->
                    val index = children.getInt(i)
                    require(index in seen.indices && !seen[index])
                    seen[index] = true
                    val node = nodes.getJSONObject(index).only("name", "mesh", "translation", "children")
                    val translation = node.vector("translation", 3)
                    repeat(3) { translation[it] += parent[it] }
                    if (node.has("mesh")) addMesh(node.getInt("mesh"), translation)
                    if (node.has("children")) visit(node.getJSONArray("children"), translation)
                }
            }
            val scene = root.getJSONArray("scenes").getJSONObject(root.getInt("scene"))
            visit(scene.getJSONArray("nodes"), FloatArray(3))
            require(parts.isNotEmpty())
            return GarageModel(parts, images)
        }

        private fun JSONObject.only(vararg fields: String): JSONObject {
            for (key in keys()) require(key in fields) { "Unsupported s4_b85.glb field $key" }
            return this
        }

        private fun JSONObject.vector(key: String, size: Int, default: Float = 0f): FloatArray {
            if (!has(key)) return FloatArray(size) { default }
            val values = getJSONArray(key)
            require(values.length() == size)
            return FloatArray(size) { values.getDouble(it).toFloat().also { n -> require(n.isFinite()) } }
        }

        private inline fun <T> JSONArray.objects(read: (JSONObject) -> T) = List(length()) { read(getJSONObject(it)) }
    }
}
