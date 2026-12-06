package cn.infnetwork.easybuildai.construction

import cn.infnetwork.easybuildai.api.BuildRegion
import com.github.luben.zstd.Zstd
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream

internal data class PreviewSection(val x: Int, val y: Int, val z: Int) {
    fun bounds() = BuildRegion(x, y, z, x + 15, y + 15, z + 15)
    fun index(x: Int, y: Int, z: Int) = ((y - this.y) * 16 + z - this.z) * 16 + x - this.x
}

internal object PreviewFrame {
    // Header, UTF-8 palette, and big-endian u16 indices in Y/Z/X order. Index zero is unknown.
    fun encode(sequence: Int, section: PreviewSection, areas: List<BuildRegion>, delta: Boolean,
               read: (Int, Int, Int) -> String?): ByteArray {
        val indices = ShortArray(4096)
        val palette = linkedMapOf<String, Int>()
        for (area in areas) {
            for (y in maxOf(section.y, area.minY())..minOf(section.y + 15, area.maxY())) {
                for (z in maxOf(section.z, area.minZ())..minOf(section.z + 15, area.maxZ())) {
                    for (x in maxOf(section.x, area.minX())..minOf(section.x + 15, area.maxX())) {
                        val state = read(x, y, z) ?: continue
                        val index = section.index(x, y, z)
                        indices[index] = palette.getOrPut(state) { palette.size + 1 }.toShort()
                    }
                }
            }
        }
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            out.writeInt(sequence)
            out.writeInt(section.x); out.writeInt(section.y); out.writeInt(section.z)
            out.writeBoolean(delta)
            out.writeShort(palette.size)
            palette.keys.forEach { state ->
                val text = state.toByteArray(Charsets.UTF_8)
                require(text.size in 1..256)
                out.writeShort(text.size)
                out.write(text)
            }
            indices.forEach { out.writeShort(it.toInt()) }
        }
        require(bytes.size() <= 1_100_000)
        return Zstd.compress(bytes.toByteArray(), 1).also { require(it.size <= 65536) }
    }
}
