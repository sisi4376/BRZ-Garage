import groovy.json.JsonOutput
import groovy.json.JsonSlurper
import java.nio.ByteBuffer
import java.nio.ByteOrder.LITTLE_ENDIAN

// The original exports share large buffer views with discarded helper meshes.
// Keep the licensed sources intact. Pack only referenced bytes in the APK,
// without changing vertex precision, index order or any of the trim ranges.
object VehicleModels {
    @Suppress("UNCHECKED_CAST")
    fun compact(source: File, output: File) {
        val input = ByteBuffer.wrap(source.readBytes()).order(LITTLE_ENDIAN)
        require(input.int == 0x46546C67 && input.int == 2 && input.int == input.capacity())
        val jsonSize = input.int
        require(input.int == 0x4E4F534A)
        val document = JsonSlurper().parse(ByteArray(jsonSize).also(input::get)) as Map<String, Any>
        val binSize = input.int
        require(input.int == 0x004E4942 && binSize == input.remaining())
        val base = input.position()
        val packed = ByteBuffer.allocate(binSize).order(LITTLE_ENDIAN)
        fun align() { while (packed.position() % 4 != 0) packed.put(0) }
        fun entries(name: String) = document[name] as List<MutableMap<String, Any>>
        val accessors = entries("accessors").groupBy { it["bufferView"] }
        entries("bufferViews").forEachIndexed { index, view ->
            require(view["buffer"] == 0)
            align()
            val start = packed.position()
            val original = base + (view["byteOffset"] as? Int ?: 0)
            val length = view["byteLength"] as Int
            val items = accessors[index]
            if (items == null) {
                packed.put(input.array(), original, length) // embedded texture
            } else for (item in items) {
                require("sparse" !in item)
                val offset = item["byteOffset"] as? Int ?: 0
                val count = item["count"] as Int
                align()
                item["byteOffset"] = packed.position() - start
                when (item["componentType"]) {
                    5125 -> {
                        require(item["type"] == "SCALAR" && offset + 4 * count <= length)
                        repeat(count) { n ->
                            val vertex = input.getInt(original + offset + 4 * n)
                            require(vertex in 0 until 65535)
                            packed.putShort(vertex.toShort())
                        }
                        item["componentType"] = 5123
                    }
                    5126 -> {
                        val stride = when (item["type"]) {
                            "VEC2" -> 8
                            "VEC3" -> 12
                            else -> error("Unexpected vehicle vertex layout")
                        }
                        require((view["byteStride"] ?: stride) == stride && offset + stride * count <= length)
                        packed.put(input.array(), original + offset, stride * count)
                    }
                    else -> error("Unexpected vehicle accessor format")
                }
            }
            view["byteOffset"] = start
            view["byteLength"] = packed.position() - start
        }
        entries("buffers").single()["byteLength"] = packed.position()
        align()
        val json = JsonOutput.toJson(document).toByteArray()
        val padded = (json.size + 3) and -4
        val header = ByteBuffer.allocate(28 + padded).order(LITTLE_ENDIAN)
        header.putInt(0x46546C67).putInt(2).putInt(header.capacity() + packed.position())
        header.putInt(padded).putInt(0x4E4F534A).put(json)
        repeat(padded - json.size) { header.put(32) }
        header.putInt(packed.position()).putInt(0x004E4942)
        output.parentFile.mkdirs()
        output.outputStream().use {
            it.write(header.array())
            it.write(packed.array(), 0, packed.position())
        }
    }
}

val models = rootProject.file("../preview/vehicle-3d/models")
val compactModels = layout.buildDirectory.dir("generated/compactModels")
tasks.register("compactVehicleModels") {
    val bodies = listOf("zd8", "zc6")
    inputs.files(bodies.map { models.resolve("$it/vehicle.glb") })
    outputs.dir(compactModels)
    doLast {
        for (body in bodies) {
            val path = "$body/vehicle.glb"
            VehicleModels.compact(models.resolve(path), compactModels.get().file(path).asFile)
        }
    }
}
