package cn.infnetwork.easybuildai.session

import cn.infnetwork.easybuildai.api.BuildRegion
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull

class QuickSelectionTest {
    private fun region(input: String, x: Int = -12, y: Int = 70, z: Int = 30) =
        QuickSelection.parse(input).region(x, y, z, -64, 320)

    @Test fun `radius expands around the player block and includes both ends`() {
        val selected = region("20")
        assertEquals(BuildRegion(-32, 50, 10, 8, 90, 50), selected)
        assertEquals(41L, selected.width())
        assertEquals(BuildRegion(-12, 70, 30, -12, 70, 30), region("0"))
    }

    @Test fun `custom vertical distances and full world height are supported`() {
        assertEquals(BuildRegion(-32, 65, 10, 8, 110, 50), region("20 5 40"))
        val full = region(" 20   FULL ")
        assertEquals(BuildRegion(-32, -64, 10, 8, 319, 50), full)
        assertNotNull(RegionLimits(256, 1000000).validate(full, -64, 320, 0.0, 0.0, 1000.0))
    }

    @Test fun `vertical ranges are clipped at world height without integer overflow`() {
        assertEquals(BuildRegion(-32, -64, 10, 8, 319, 50), region("20 2147483647 2147483647"))
        assertEquals(BuildRegion(-32, -64, 10, 8, -44, 50), region("20", y = -64))
        assertEquals(BuildRegion(-32, 299, 10, 8, 319, 50), region("20", y = 319))
        assertFailsWith<IllegalArgumentException> { region("20", y = 320) }
        assertFailsWith<IllegalArgumentException> { region("20", y = -65) }
    }

    @Test fun `horizontal limits reject excessive radius without integer overflow`() {
        assertEquals(BuildRegion(29_999_983, 70, 30, 29_999_983, 70, 30), region("0", x = 29_999_983))
        assertEquals(BuildRegion(-29_999_984, 70, 30, -29_999_984, 70, 30), region("0", x = -29_999_984))
        assertFailsWith<IllegalArgumentException> { region("1", x = 29_999_983) }
        assertFailsWith<IllegalArgumentException> { region("1", z = -29_999_984) }
        assertFailsWith<IllegalArgumentException> { region("2147483647") }
        assertFailsWith<IllegalArgumentException> {
            QuickSelection.parse("29999983 full").region(0, 0, 0, -2032, 2032)
        }
    }

    @Test fun `invalid arguments fail with usage guidance`() {
        listOf("", "-1", "1.5", "2147483648", "20 10", "20 nope", "20 -1 4", "20 4 -1",
            "20 4 2147483648", "20 full 4", "20 1 2 3").forEach { input ->
            assertEquals(QuickSelection.USAGE,
                assertFailsWith<IllegalArgumentException> { QuickSelection.parse(input) }.message)
        }
    }
}
