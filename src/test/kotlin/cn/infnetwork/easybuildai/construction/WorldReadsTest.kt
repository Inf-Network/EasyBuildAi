package cn.infnetwork.easybuildai.construction

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class WorldReadsTest {
    @Test fun `inclusive limits reject out of bounds volume density and samples`() {
        val region = ReadRegion(0, 0, 0, 3, 3, 3, 1)
        assertEquals(64L, region.validate(4, 4, 4, 64, 64, 1))
        assertFailsWith<IllegalArgumentException> { region.validate(3, 4, 4, 64, 64, 1) }
        assertFailsWith<IllegalArgumentException> { region.validate(4, 4, 4, 63, 64, 1) }
        assertFailsWith<IllegalArgumentException> { region.validate(4, 4, 4, 64, 63, 1) }
        assertFailsWith<IllegalArgumentException> { region.validate(4, 4, 4, 64, 64, 2) }
        assertFailsWith<IllegalArgumentException> { region.copy(step = 0).validate(4, 4, 4, 64, 64, 1) }
    }
    @Test fun `heightmap searches downward and snapshot samples exact coordinates`() {
        val region = ReadRegion(0, 0, 0, 1, 3, 0, 1)
        val seen = mutableListOf<Voxel>()
        val scan = WorldReadScan(region, true)
        while (!scan.done) scan.next({
            seen.add(it)
            if (it.x == 0 && it.y == 2) "minecraft:stone" else "minecraft:air"
        }, 4096)
        assertEquals(listOf(3, 2, 3, 2, 1, 0), seen.map { it.y })
        seen.clear()
        val exact = WorldReadScan(region.copy(step = 2), false)
        while (!exact.done) exact.next({ seen.add(it); "minecraft:oak_log[axis=x]" }, 4096)
        assertEquals(listOf(0, 2), seen.map { it.y })
    }
    @Test fun `response cap aborts before returning oversized data`() {
        val scan = WorldReadScan(ReadRegion(0, 0, 0, 0, 0, 0, 1), false)
        assertFailsWith<IllegalArgumentException> {
            scan.next({ "minecraft:stone" }, 256)
        }
    }
}
