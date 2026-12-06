package cn.infnetwork.easybuildai.construction

import cn.infnetwork.easybuildai.api.BuildRegion
import cn.infnetwork.easybuildai.session.BuildSession
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class WorldReadsTest {
    @Test fun `inclusive limits reject out of bounds volume density and samples`() {
        val region = ReadRegion(0, 0, 0, 3, 3, 3, 1)
        assertEquals(64L, region.validate(BuildRegion(0, 0, 0, 3, 3, 3), 64, 64, 1))
        assertFailsWith<IllegalArgumentException> { region.validate(BuildRegion(0, 0, 0, 2, 3, 3), 64, 64, 1) }
        assertFailsWith<IllegalArgumentException> { region.validate(BuildRegion(0, 0, 0, 3, 3, 3), 63, 64, 1) }
        assertFailsWith<IllegalArgumentException> { region.validate(BuildRegion(0, 0, 0, 3, 3, 3), 64, 63, 1) }
        assertFailsWith<IllegalArgumentException> { region.validate(BuildRegion(0, 0, 0, 3, 3, 3), 64, 64, 2) }
        assertFailsWith<IllegalArgumentException> { region.copy(step = 0).validate(BuildRegion(0, 0, 0, 3, 3, 3), 64, 64, 1) }
    }
    @Test fun `snapshots include only sampled chunks even across negative world coordinates`() {
        val request = ReadRegion(0, 0, 0, 63, 1, 63, 32)
        assertEquals(listOf(-1 to -1, -1 to 1, 1 to -1, 1 to 1), request.sampledChunks(-1, -1, 4))
        assertFailsWith<IllegalArgumentException> { request.sampledChunks(-1, -1, 3) }
        assertEquals(listOf(0 to 0, 1 to 0), ReadRegion(0, 0, 0, 1, 0, 0, 1).sampledChunks(15, 0, 2))
    }
    @Test fun `heightmap searches downward and snapshot samples exact coordinates`() {
        val region = ReadRegion(0, 0, 0, 1, 3, 0, 1)
        val seen = mutableListOf<Voxel>()
        val scan = WorldReadScan(region, ReadFormat.HEIGHTMAP)
        while (!scan.done) scan.next({
            seen.add(it)
            if (it.x == 0 && it.y == 2) "minecraft:stone" else "minecraft:air"
        }, 4096)
        assertEquals(listOf(3, 2, 3, 2, 1, 0), seen.map { it.y })
        seen.clear()
        val exact = WorldReadScan(region.copy(step = 2), ReadFormat.SAMPLES)
        while (!exact.done) exact.next({ seen.add(it); "minecraft:oak_log[axis=x]" }, 4096)
        assertEquals(listOf(0, 2), seen.map { it.y })
    }
    @Test fun `column runs preserve exact states including air and sampled Y coordinates`() {
        val region = ReadRegion(0, 1, 0, 2, 8, 0, 2)
        val scan = WorldReadScan(region, ReadFormat.COLUMNS)
        val session = BuildSession(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
            BuildRegion(0, 0, 0, 2, 8, 0))
        while (!scan.done) scan.next({ b ->
            if (b.x == 0 && b.y in 3..5) "minecraft:oak_log[axis=x]" else "minecraft:air"
        }, 4096)
        val result = scan.result(session)
        assertEquals(1, result.get("min_y").asInt)
        assertEquals(2, result.get("step").asInt)
        assertEquals(
            """[{"x":0,"z":0,"runs":[[1,"minecraft:air"],[2,"minecraft:oak_log[axis=x]"],[1,"minecraft:air"]]},{"x":2,"z":0,"runs":[[4,"minecraft:air"]]}]""",
            result.getAsJsonArray("columns").toString())
    }
    @Test fun `response cap aborts before returning oversized data`() {
        val scan = WorldReadScan(ReadRegion(0, 0, 0, 0, 0, 0, 1), ReadFormat.SAMPLES)
        assertFailsWith<IllegalArgumentException> {
            scan.next({ "minecraft:stone" }, 256)
        }
    }
}
