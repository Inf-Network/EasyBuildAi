package cn.infnetwork.easybuildai.session

import cn.infnetwork.easybuildai.api.BuildRegion

internal data class RegionLimits(val maxAxis: Long, val maxVolume: Long) {
    init {
        require(maxAxis in 1..60_000_000 && maxVolume > 0) { "Invalid session limits" }
    }

    fun validateAreas(areas: List<BuildRegion>, minHeight: Int, maxHeight: Int,
                      centerX: Double, centerZ: Double, borderSize: Double): String? {
        val bounds = areas.envelope()
        if (bounds.width() > maxAxis || bounds.height() > maxAxis || bounds.length() > maxAxis) {
            return "工程范围单边尺寸超过上限 $maxAxis。"
        }
        var remaining = maxVolume
        for (area in areas) {
            validate(area, minHeight, maxHeight, centerX, centerZ, borderSize)?.let { return it }
            if (area.width() > remaining / area.height() ||
                area.width() * area.height() > remaining / area.length()) return "工程选区总量超过上限 $maxVolume。"
            remaining -= area.width() * area.height() * area.length()
        }
        return null
    }

    fun validate(r: BuildRegion, minHeight: Int, maxHeight: Int,
                 centerX: Double, centerZ: Double, borderSize: Double): String? {
        if (r.minX() < -29_999_984 || r.maxX() > 29_999_983 ||
            r.minZ() < -29_999_984 || r.maxZ() > 29_999_983 ||
            r.minY() < minHeight || r.maxY() >= maxHeight) return "选区超出世界坐标或高度限制。"
        val half = borderSize / 2
        if (r.minX() < centerX - half || r.maxX().toDouble() + 1 > centerX + half ||
            r.minZ() < centerZ - half || r.maxZ().toDouble() + 1 > centerZ + half) return "选区超出当前世界边界。"
        if (r.width() > maxAxis || r.height() > maxAxis || r.length() > maxAxis) return "选区单边尺寸超过上限 $maxAxis。"
        // Division avoids overflow even for deliberately extreme configuration values.
        if (r.width() > maxVolume / r.height() ||
            r.width() * r.height() > maxVolume / r.length()) return "选区体积超过上限 $maxVolume。"
        return null
    }
}
