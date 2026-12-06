package cn.infnetwork.easybuildai.session

import cn.infnetwork.easybuildai.api.BuildRegion
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertFailsWith

class RegionLimitsTest {
    private fun validate(region: BuildRegion, limits: RegionLimits = RegionLimits(256, 1000000)) =
        limits.validate(region, -64, 320, 0.0, 0.0, 1000.0)

    @Test fun `world height and full block footprint must be inside border`() {
        assertNull(validate(BuildRegion(-500, -64, -500, 499, 319, 499), RegionLimits(1000, 384000000)))
        assertNotNull(validate(BuildRegion(-501, 0, 0, 0, 1, 1)))
        assertNotNull(validate(BuildRegion(0, 0, 0, 500, 1, 1)))
        assertNotNull(validate(BuildRegion(0, -65, 0, 1, 1, 1)))
        assertNotNull(validate(BuildRegion(0, 0, 0, 1, 320, 1)))
    }

    @Test fun `size and volume are inclusive and exact`() {
        val region = BuildRegion(0, 0, 0, 31, 15, 23)
        assertNull(validate(region, RegionLimits(32, 12288)))
        assertNotNull(validate(region, RegionLimits(31, 12288)))
        assertNotNull(validate(region, RegionLimits(32, 12287)))
        assertNull(validate(BuildRegion(0, 0, 0, 0, 0, 0), RegionLimits(1, 1)))
    }

    @Test fun `disjoint expansion counts occupied blocks without counting the gap`() {
        val areas = listOf(BuildRegion(0, 0, 0, 2, 1, 0), BuildRegion(8, 0, 0, 9, 1, 0))
        fun validate(limits: RegionLimits) = limits.validateAreas(areas, 0, 10, 0.0, 0.0, 100.0)
        assertNull(validate(RegionLimits(10, 10)))
        assertNotNull(validate(RegionLimits(10, 9)))
        assertNotNull(validate(RegionLimits(9, 10)))
    }

    @Test fun `look direction selects the strongest axis including vertical`() {
        assertEquals(ExpansionDirection.EAST, ExpansionDirection.fromView(0.8, 0.1, -0.6))
        assertEquals(ExpansionDirection.WEST, ExpansionDirection.fromView(-0.8, 0.1, -0.6))
        assertEquals(ExpansionDirection.SOUTH, ExpansionDirection.fromView(0.3, 0.2, 0.9))
        assertEquals(ExpansionDirection.NORTH, ExpansionDirection.fromView(0.3, 0.2, -0.9))
        assertEquals(ExpansionDirection.UP, ExpansionDirection.fromView(0.4, 0.8, 0.4))
        assertEquals(ExpansionDirection.DOWN, ExpansionDirection.fromView(0.4, -0.8, 0.4))
    }

    @Test fun `extreme coordinates cannot wrap size arithmetic`() {
        assertNotNull(validate(BuildRegion(Int.MIN_VALUE, 0, 0, Int.MAX_VALUE, 1, 1)))
        assertNull(RegionLimits(60000000, Long.MAX_VALUE).validate(
            BuildRegion(-29999984, -64, -29999984, 29999983, 319, 29999983), -64, 320, 0.0, 0.0, 60000000.0
        ))
        assertFailsWith<IllegalArgumentException> { BuildRegion(2, 0, 0, 1, 1, 1) }
    }
}
