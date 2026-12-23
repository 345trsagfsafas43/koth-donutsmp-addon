package dev.koth.addon.donutsmp.engine;

/**
 * Pure-Java vein-stack pocket scan (Gooba VelocityDetector mechanism, donor
 * lines 334-369 code table, 564-657 grid/scan, 677-872 area/stack/keep/shaft).
 * Re-implemented against our codes so the verdict math is unit-testable without
 * Minecraft classes. Grid is 20x20 with a 2-block apron (lx/lz -2..17) and
 * 45 Y layers (world Y -1..43); scan examines Y 0..42.
 *
 * Codes: 0 other-solid, 1 air, 2 missing-chunk, 3 stone, 4 deepslate,
 * 10 diorite, 11 andesite, 12 granite, 13 dirt, 14 clay, 15 gravel.
 * vein(c) := c >= 10 (non-stone filler intrusions); filler(c) := c == 3 (stone);
 * carries(c) := c == 3 || c == 4 (wall that can carry a stack).
 */
public final class VeinPocketScan {
    public static final int WIDTH = 20;
    public static final int HEIGHT = 45;
    public static final int APRON = 2;
    public static final int MIN_Y = 0;
    public static final int MAX_Y = 42;

    public static final byte CODE_OTHER = 0;
    public static final byte CODE_AIR = 1;
    public static final byte CODE_MISSING = 2;
    public static final byte CODE_STONE = 3;
    public static final byte CODE_DEEPSLATE = 4;
    public static final byte CODE_DIORITE = 10;
    public static final byte CODE_ANDESITE = 11;
    public static final byte CODE_GRANITE = 12;
    public static final byte CODE_DIRT = 13;
    public static final byte CODE_CLAY = 14;
    public static final byte CODE_GRAVEL = 15;

    private static final int[] SIDE_X = {1, -1, 0, 0};
    private static final int[] SIDE_Z = {0, 0, 1, -1};
    private static final int[] CORNER_X = {1, 1, -1, -1};
    private static final int[] CORNER_Z = {1, -1, 1, -1};

    public record Result(boolean hit, int tallest, int bottomX, int bottomY, int bottomZ, boolean unsure) {
        public static final Result NONE = new Result(false, 0, 0, 0, 0, false);
    }

    private final byte[] grid = new byte[WIDTH * WIDTH * HEIGHT];
    private final int[] groupX = new int[4];
    private final int[] groupZ = new int[4];
    private int groupSize;
    private byte wall;
    private boolean guessed;
    private final int[] stackTop = new int[256];
    private final int[] stackShape = new int[256];
    private final int[] stackHeight = new int[256];
    private final byte[] stackWall = new byte[256];
    private final boolean[] stackGuessed = new boolean[256];
    private int need;
    private int tallest;
    private int bottomX;
    private int bottomY;
    private int bottomZ;
    private boolean hasBottom;
    private boolean unsure;
    private int startX;
    private int startZ;

    /** Donor code() mapping (lines 334-353). */
    public static byte codeOf(int blockIdKind) {
        return switch (blockIdKind) {
            case 0 -> CODE_STONE;
            case 1 -> CODE_DEEPSLATE;
            case 2 -> CODE_DIORITE;
            case 3 -> CODE_ANDESITE;
            case 4 -> CODE_GRANITE;
            case 5 -> CODE_DIRT;
            case 6 -> CODE_CLAY;
            case 7 -> CODE_GRAVEL;
            case 8 -> CODE_AIR;
            default -> CODE_OTHER;
        };
    }

    public static boolean vein(byte c) {
        return c >= 10;
    }

    public static boolean filler(byte c) {
        return c == CODE_STONE;
    }

    public static boolean carries(byte c) {
        return c == CODE_STONE || c == CODE_DEEPSLATE;
    }

    /** Loads a 20x20x45 grid (index gy*400 + (lz+2)*20 + lx+2). */
    public void load(byte[] source) {
        if (source == null || source.length < grid.length) {
            java.util.Arrays.fill(grid, CODE_MISSING);
            return;
        }
        System.arraycopy(source, 0, grid, 0, grid.length);
    }

    private byte g(int lx, int y, int lz) {
        int gy = y + 1;
        return lx >= -2 && lx < 18 && lz >= -2 && lz < 18 && gy >= 0 && gy < HEIGHT
                ? grid[(gy * WIDTH + lz + 2) * WIDTH + lx + 2] : CODE_OTHER;
    }

    private byte seen(int x, int y, int z) {
        byte c = g(x, y, z);
        if (c != CODE_MISSING) {
            return c;
        }
        guessed = true;
        return wall == 0 ? CODE_DIORITE : wall;
    }

    private boolean sameWall(byte c) {
        if (wall == 0) {
            wall = c;
        }
        return c == wall;
    }

    public Result scan(int startX, int startZ, int need, boolean noHoles) {
        this.startX = startX;
        this.startZ = startZ;
        this.need = Math.max(1, need);
        this.tallest = 0;
        this.hasBottom = false;
        this.bottomX = 0;
        this.bottomY = 0;
        this.bottomZ = 0;
        this.unsure = false;
        java.util.Arrays.fill(stackTop, Integer.MIN_VALUE);
        for (int y = MIN_Y; y <= MAX_Y; y++) {
            for (int lz = 0; lz < 16; lz++) {
                for (int lx = 0; lx < 16; lx++) {
                    if (filler(g(lx, y, lz)) && isArea(lx, y, lz)) {
                        stack(lx, y, lz);
                    }
                }
            }
        }
        for (int i = 0; i < 256; i++) {
            keep(i);
        }
        boolean hit = hasBottom && tallest >= this.need;
        if (hit && noHoles && hasOpenShaft()) {
            hit = false;
        }
        if (!hit) {
            return new Result(false, tallest, bottomX, bottomY, bottomZ, unsure);
        }
        return new Result(true, tallest, bottomX, bottomY, bottomZ, false);
    }

    private boolean isArea(int x0, int y, int z0) {
        guessed = false;
        wall = 0;
        byte w = seen(x0 - 1, y, z0);
        if (!vein(w) || !sameWall(w)) {
            return false;
        }
        byte n = seen(x0, y, z0 - 1);
        if (!vein(n) || !sameWall(n)) {
            return false;
        }
        groupX[0] = x0;
        groupZ[0] = z0;
        int size = 1;
        int maxX = x0;
        int minZ = z0;
        int maxZ = z0;
        for (int i = 0; i < size; i++) {
            for (int side = 0; side < 4; side++) {
                int x = groupX[i] + SIDE_X[side];
                int z = groupZ[i] + SIDE_Z[side];
                if (inGroup(x, z, size)) {
                    continue;
                }
                byte c = seen(x, y, z);
                if (vein(c)) {
                    if (!sameWall(c)) {
                        return false;
                    }
                } else {
                    if (!filler(c)) {
                        return false;
                    }
                    if (x < x0 || (x == x0 && z < z0)) {
                        return false;
                    }
                    maxX = Math.max(maxX, x);
                    minZ = Math.min(minZ, z);
                    maxZ = Math.max(maxZ, z);
                    if (maxX - x0 > 1 || maxZ - minZ > 1 || size == 4) {
                        return false;
                    }
                    groupX[size] = x;
                    groupZ[size] = z;
                    size++;
                }
            }
        }
        for (int i = 0; i < size; i++) {
            for (int corner = 0; corner < 4; corner++) {
                int x = groupX[i] + CORNER_X[corner];
                int z = groupZ[i] + CORNER_Z[corner];
                if (inGroup(x, z, size)) {
                    continue;
                }
                byte c = seen(x, y, z);
                if (!vein(c) || !sameWall(c)) {
                    return false;
                }
            }
        }
        for (int i = 0; i < size; i++) {
            if (g(groupX[i], y + 1, groupZ[i]) == CODE_AIR
                    || g(groupX[i], y - 1, groupZ[i]) == CODE_AIR) {
                return false;
            }
        }
        groupSize = size;
        return true;
    }

    private boolean inGroup(int x, int z, int size) {
        for (int i = 0; i < size; i++) {
            if (groupX[i] == x && groupZ[i] == z) {
                return true;
            }
        }
        return false;
    }

    private int shape(int x0, int z0) {
        int shape = 0;
        for (int i = 0; i < groupSize; i++) {
            shape |= 1 << (groupX[i] - x0) * 3 + (groupZ[i] - z0) + 1;
        }
        return shape;
    }

    private void stack(int x, int y, int z) {
        int i = z << 4 | x;
        int shape = shape(x, z);
        boolean onTop = stackTop[i] == y - 1 && stackShape[i] == shape && stackWall[i] == wall;
        if (!onTop) {
            keep(i);
        }
        stackTop[i] = y;
        stackShape[i] = shape;
        stackWall[i] = wall;
        stackHeight[i] = onTop ? stackHeight[i] + 1 : 1;
        stackGuessed[i] = guessed || (onTop && stackGuessed[i]);
    }

    private void keep(int i) {
        int top = stackTop[i];
        int height = stackHeight[i];
        if (top == Integer.MIN_VALUE || height < need) {
            return;
        }
        stackTop[i] = Integer.MIN_VALUE;
        int shape = stackShape[i];
        int x = i & 15;
        int z = i >> 4;
        if (!goesOn(x, top + 1, z, shape) || !goesOn(x, top - height, z, shape)) {
            return;
        }
        if (stackGuessed[i]) {
            unsure = true;
            return;
        }
        int lowestX = startX + x;
        int lowestY = top - height + 1;
        int lowestZ = startZ + z;
        if (height > tallest || (height == tallest && hasBottom && lowestY < bottomY)) {
            tallest = height;
            bottomX = lowestX;
            bottomY = lowestY;
            bottomZ = lowestZ;
            hasBottom = true;
        }
    }

    private boolean goesOn(int x0, int y, int z0, int shape) {
        for (int bit = 0; bit < 6; bit++) {
            if ((shape >> bit & 1) != 0) {
                byte c = g(x0 + bit / 3, y, z0 + bit % 3 - 1);
                if (c == CODE_MISSING) {
                    unsure = true;
                    return false;
                }
                if (!carries(c)) {
                    return false;
                }
            }
        }
        return true;
    }

    private boolean hasOpenShaft() {
        for (int y = 0; y <= 39; y++) {
            for (int lz = 0; lz < 16; lz++) {
                for (int lx = 0; lx < 16; lx++) {
                    if (g(lx, y, lz) != CODE_AIR) {
                        continue;
                    }
                    for (int axis = 0; axis < 3; axis++) {
                        boolean deep = true;
                        for (int dy = 0; dy < 4 && deep; dy++) {
                            deep = holeSlice(lx, y + dy, lz, axis);
                        }
                        if (deep) {
                            return true;
                        }
                    }
                }
            }
        }
        return false;
    }

    private boolean holeSlice(int x, int y, int z, int axis) {
        int size = axis == 0 ? 1 : 3;
        int ax = axis == 2 ? 0 : 1;
        int az = axis == 2 ? 1 : 0;
        int cx = az;
        int cz = ax;
        if (g(x - ax, y, z - az) == CODE_AIR || g(x + ax * size, y, z + az * size) == CODE_AIR) {
            return false;
        }
        for (int i = 0; i < size; i++) {
            int qx = x + ax * i;
            int qz = z + az * i;
            if (g(qx, y, qz) != CODE_AIR || g(qx + cx, y, qz + cz) == CODE_AIR
                    || g(qx - cx, y, qz - cz) == CODE_AIR) {
                return false;
            }
        }
        return true;
    }
}
