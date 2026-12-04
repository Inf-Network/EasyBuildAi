package cn.infnetwork.easybuildai.api;

/** Inclusive integer cuboid. All size arithmetic uses long to avoid coordinate overflow. */
public record BuildRegion(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
    public BuildRegion {
        if (minX > maxX || minY > maxY || minZ > maxZ) {
            throw new IllegalArgumentException("Invalid cuboid");
        }
    }

    public long width() { return (long) maxX - minX + 1; }
    public long height() { return (long) maxY - minY + 1; }
    public long length() { return (long) maxZ - minZ + 1; }

    public boolean overlaps(BuildRegion other) {
        return minX <= other.maxX && maxX >= other.minX
                && minY <= other.maxY && maxY >= other.minY
                && minZ <= other.maxZ && maxZ >= other.minZ;
    }
}
