package cn.infnetwork.easybuildai.session

import cn.infnetwork.easybuildai.api.BuildRegion
import java.util.Locale
import kotlin.math.abs

internal const val MAX_SESSION_AREAS = 32

internal fun List<BuildRegion>.envelope() = BuildRegion(
    minOf { it.minX() }, minOf { it.minY() }, minOf { it.minZ() },
    maxOf { it.maxX() }, maxOf { it.maxY() }, maxOf { it.maxZ() },
)

internal fun BuildRegion.relativeTo(origin: BuildRegion) = BuildRegion(
    minX() - origin.minX(), minY() - origin.minY(), minZ() - origin.minZ(),
    maxX() - origin.minX(), maxY() - origin.minY(), maxZ() - origin.minZ(),
)

/** Up to six disjoint slabs remain after removing the intersection of two cuboids. */
private fun BuildRegion.subtract(other: BuildRegion): List<BuildRegion> {
    if (!overlaps(other)) return listOf(this)
    val x0 = maxOf(minX(), other.minX())
    val x1 = minOf(maxX(), other.maxX())
    val y0 = maxOf(minY(), other.minY())
    val y1 = minOf(maxY(), other.maxY())
    val z0 = maxOf(minZ(), other.minZ())
    val z1 = minOf(maxZ(), other.maxZ())
    return buildList {
        if (minX() < x0) add(BuildRegion(minX(), minY(), minZ(), x0 - 1, maxY(), maxZ()))
        if (x1 < maxX()) add(BuildRegion(x1 + 1, minY(), minZ(), maxX(), maxY(), maxZ()))
        if (minY() < y0) add(BuildRegion(x0, minY(), minZ(), x1, y0 - 1, maxZ()))
        if (y1 < maxY()) add(BuildRegion(x0, y1 + 1, minZ(), x1, maxY(), maxZ()))
        if (minZ() < z0) add(BuildRegion(x0, y0, minZ(), x1, y1, z0 - 1))
        if (z1 < maxZ()) add(BuildRegion(x0, y0, z1 + 1, x1, y1, maxZ()))
    }
}

internal fun BuildRegion.outside(areas: List<BuildRegion>): List<BuildRegion> {
    var remaining = listOf(this)
    for (area in areas) {
        remaining = remaining.flatMap { it.subtract(area) }
        if (remaining.isEmpty()) break
    }
    return remaining
}

/** Input volume has already been bounded and occupied areas do not overlap. */
internal fun BuildRegion.coveredBy(areas: List<BuildRegion>): Boolean {
    val covered = areas.filter(::overlaps).sumOf {
        val x = minOf(maxX(), it.maxX()).toLong() - maxOf(minX(), it.minX()) + 1
        val y = minOf(maxY(), it.maxY()).toLong() - maxOf(minY(), it.minY()) + 1
        val z = minOf(maxZ(), it.maxZ()).toLong() - maxOf(minZ(), it.minZ()) + 1
        x * y * z
    }
    return covered == width() * height() * length()
}

internal enum class ExpansionDirection {
    EAST, WEST, UP, DOWN, SOUTH, NORTH;

    fun slabs(areas: List<BuildRegion>, blocks: Int): List<BuildRegion> {
        require(blocks in 1..60_000_000) { "扩展格数必须为正整数且不超过 60000000" }
        val boundary = areas.envelope()
        return areas.mapNotNull { r ->
            when (this) {
                EAST -> if (r.maxX() == boundary.maxX()) BuildRegion(r.maxX() + 1, r.minY(), r.minZ(), Math.addExact(r.maxX(), blocks), r.maxY(), r.maxZ()) else null
                WEST -> if (r.minX() == boundary.minX()) BuildRegion(Math.subtractExact(r.minX(), blocks), r.minY(), r.minZ(), r.minX() - 1, r.maxY(), r.maxZ()) else null
                UP -> if (r.maxY() == boundary.maxY()) BuildRegion(r.minX(), r.maxY() + 1, r.minZ(), r.maxX(), Math.addExact(r.maxY(), blocks), r.maxZ()) else null
                DOWN -> if (r.minY() == boundary.minY()) BuildRegion(r.minX(), Math.subtractExact(r.minY(), blocks), r.minZ(), r.maxX(), r.minY() - 1, r.maxZ()) else null
                SOUTH -> if (r.maxZ() == boundary.maxZ()) BuildRegion(r.minX(), r.minY(), r.maxZ() + 1, r.maxX(), r.maxY(), Math.addExact(r.maxZ(), blocks)) else null
                NORTH -> if (r.minZ() == boundary.minZ()) BuildRegion(r.minX(), r.minY(), Math.subtractExact(r.minZ(), blocks), r.maxX(), r.maxY(), r.minZ() - 1) else null
            }
        }
    }

    companion object {
        fun parse(value: String): ExpansionDirection? = entries.firstOrNull { it.name == value.uppercase(Locale.ROOT) }

        fun fromView(x: Double, y: Double, z: Double): ExpansionDirection = when {
            abs(y) >= abs(x) && abs(y) >= abs(z) -> if (y > 0) UP else DOWN
            abs(x) >= abs(z) -> if (x > 0) EAST else WEST
            else -> if (z > 0) SOUTH else NORTH
        }
    }
}
