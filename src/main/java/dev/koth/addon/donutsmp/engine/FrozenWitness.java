package dev.koth.addon.donutsmp.engine;

import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

/**
 * Tracks non-player path-aware mobs that have not moved for 40 seconds. Their chunks are treated as
 * frozen witnesses: signals centred on a frozen chunk are masked and its neighbours are halved.
 * This is the frozen-chunk guard from Anubis PlayerBypassModule, extracted to plain Java for tests.
 */
public final class FrozenWitness {
    public static final long FROZEN_AFTER_NANOS = 40_000_000_000L;
    private static final double MOVE_EPSILON_SQR = 1.0E-4;

    private static final class Track {
        private long chunkKey;
        private double x;
        private double y;
        private double z;
        private long lastMoved;

        private Track(long chunkKey, double x, double y, double z, long now) {
            this.chunkKey = chunkKey;
            this.x = x;
            this.y = y;
            this.z = z;
            this.lastMoved = now;
        }
    }

    private final Map<Integer, Track> tracks = new HashMap<>();
    private final LongOpenHashSet frozen = new LongOpenHashSet();

    public void observe(int entityId, long chunkKey, double x, double y, double z, long now) {
        Track track = this.tracks.get(entityId);
        if (track == null) {
            this.tracks.put(entityId, new Track(chunkKey, x, y, z, now));
            return;
        }
        if (track.chunkKey != chunkKey) {
            track.chunkKey = chunkKey;
            track.x = x;
            track.y = y;
            track.z = z;
            track.lastMoved = now;
            return;
        }
        double dx = x - track.x;
        double dy = y - track.y;
        double dz = z - track.z;
        if (dx * dx + dy * dy + dz * dz > MOVE_EPSILON_SQR) {
            track.x = x;
            track.y = y;
            track.z = z;
            track.lastMoved = now;
        }
    }

    /** Drops entities no longer seen and rebuilds the frozen chunk set. */
    public void sweep(IntOpenHashSet seen, long now) {
        this.frozen.clear();
        Iterator<Map.Entry<Integer, Track>> iterator = this.tracks.entrySet().iterator();
        while (iterator.hasNext()) {
            Map.Entry<Integer, Track> entry = iterator.next();
            if (!seen.contains(entry.getKey().intValue())) {
                iterator.remove();
                continue;
            }
            Track track = entry.getValue();
            if (now - track.lastMoved >= FROZEN_AFTER_NANOS) {
                this.frozen.add(track.chunkKey);
            }
        }
    }

    /** Chunks with a mob that moved within the window. Local entity state only, survives packet filtering. */
    public LongOpenHashSet activeChunks(long now, long windowNanos) {
        LongOpenHashSet active = new LongOpenHashSet();
        for (Track track : this.tracks.values()) {
            if (now - track.lastMoved <= windowNanos) {
                active.add(track.chunkKey);
            }
        }
        return active;
    }

    public LongOpenHashSet frozen() {
        return this.frozen;
    }

    public int tracked() {
        return this.tracks.size();
    }

    public void clear() {
        this.tracks.clear();
        this.frozen.clear();
    }
}
