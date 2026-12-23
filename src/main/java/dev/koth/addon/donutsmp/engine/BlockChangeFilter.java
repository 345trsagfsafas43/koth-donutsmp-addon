package dev.koth.addon.donutsmp.engine;

import java.util.Set;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.registry.tag.BlockTags;

/**
 * Separates server-side random ticks / natural block changes from player-caused edits.
 * Adapted from Anubis SimulationSignals.ticked / ignored (Mojang mappings -> Yarn).
 */
public final class BlockChangeFilter {
    private static final Set<Block> GROWS_FROM_AIR = Set.of(
            Blocks.SUGAR_CANE,
            Blocks.CACTUS,
            Blocks.BAMBOO,
            Blocks.BAMBOO_SAPLING,
            Blocks.MELON,
            Blocks.PUMPKIN,
            Blocks.SNOW,
            Blocks.FIRE,
            Blocks.SOUL_FIRE,
            Blocks.BROWN_MUSHROOM,
            Blocks.RED_MUSHROOM,
            Blocks.CHORUS_PLANT,
            Blocks.CHORUS_FLOWER
    );

    private static final Set<Block> GONE_TO_AIR = Set.of(
            Blocks.SNOW,
            Blocks.FIRE,
            Blocks.SOUL_FIRE,
            Blocks.TURTLE_EGG,
            Blocks.SNIFFER_EGG,
            Blocks.FROGSPAWN
    );

    private static final Set<Block> NOISE = Set.of(
            Blocks.POINTED_DRIPSTONE,
            Blocks.CAVE_VINES,
            Blocks.CAVE_VINES_PLANT,
            Blocks.SWEET_BERRY_BUSH,
            Blocks.BEEHIVE,
            Blocks.BEE_NEST,
            Blocks.VINE,
            Blocks.WEEPING_VINES,
            Blocks.WEEPING_VINES_PLANT,
            Blocks.TWISTING_VINES,
            Blocks.TWISTING_VINES_PLANT
    );

    private BlockChangeFilter() {
    }

    public static boolean isNoise(BlockState state) {
        return state == null || NOISE.contains(state.getBlock());
    }

    /** True only for identical states (reference or full equality) — same block
     *  with different properties is a real change, not a no-op (AUDIT §3.7). */
    public static boolean sameChange(BlockState previous, BlockState next) {
        return previous == next || (previous != null && previous.equals(next));
    }

    /** Classification result with reason (AUDIT §3.6): UNKNOWN never counts as natural. */
    public enum Kind {
        NATURAL,
        PLAYER_EDIT,
        UNKNOWN
    }

    public static Kind classify(BlockState previous, BlockState next) {
        if (previous == null || next == null) {
            return Kind.UNKNOWN;
        }
        if (sameChange(previous, next)) {
            return Kind.NATURAL;
        }
        return naturalTick(previous, next) ? Kind.NATURAL : Kind.PLAYER_EDIT;
    }

    /**
     * True when the server could have produced this change from a random tick or natural growth.
     * Those changes are still useful as simulation evidence (TICK_CHANGE) but are not player edits.
     * AUDIT §3.6: fluid presence alone no longer implies natural (bucket edits exist);
     * same-block property changes are not natural either (see classify()); nulls are UNKNOWN.
     */
    public static boolean naturalTick(BlockState previous, BlockState next) {
        if (previous == null || next == null) {
            return false;
        }
        if (sameChange(previous, next)) {
            return true;
        }
        Block from = previous.getBlock();
        Block to = next.getBlock();
        // Same-block property transitions (lever/door/crop age): ambiguous —
        // treat as player edits unless a known natural rule below matches.
        // Fluid propagation: both sides flowing same fluid with same level
        // trend reads natural; source placement/removal reads as edit.
        if (!previous.getFluidState().isEmpty() || !next.getFluidState().isEmpty()) {
            return isFluidPropagation(previous, next);
        }
        if (previous.isIn(BlockTags.LEAVES) && next.isAir()) {
            return true;
        }
        if (previous.isAir() && next.isIn(BlockTags.LEAVES)) {
            return true;
        }
        if (previous.isIn(BlockTags.SAPLINGS) && (next.isIn(BlockTags.LOGS) || next.isIn(BlockTags.LEAVES))) {
            return true;
        }
        if (previous.isIn(BlockTags.CROPS) && next.isAir()) {
            return true;
        }
        if (from == Blocks.DIRT && (to == Blocks.GRASS_BLOCK || to == Blocks.MYCELIUM)) {
            return true;
        }
        if (from == Blocks.GRASS_BLOCK && to == Blocks.DIRT) {
            return true;
        }
        if (from == Blocks.FARMLAND && to == Blocks.DIRT) {
            return true;
        }
        if (from == Blocks.MELON_STEM && to == Blocks.ATTACHED_MELON_STEM) {
            return true;
        }
        if (from == Blocks.PUMPKIN_STEM && to == Blocks.ATTACHED_PUMPKIN_STEM) {
            return true;
        }
        if (previous.isAir() && GROWS_FROM_AIR.contains(to)) {
            return true;
        }
        if (next.isAir() && GONE_TO_AIR.contains(from)) {
            return true;
        }
        return NOISE.contains(from) || NOISE.contains(to);
    }

    /**
     * Fluid propagation heuristic: same fluid on both sides with the flowing
     * level decreasing/increasing naturally. Source<->flowing transitions
     * (bucket use) are NOT propagation. Waterlogged-only changes (same block,
     * different waterlogged flag) are ambiguous and read as edits.
     */
    private static boolean isFluidPropagation(BlockState previous, BlockState next) {
        var prevFluid = previous.getFluidState();
        var nextFluid = next.getFluidState();
        if (prevFluid.isEmpty() || nextFluid.isEmpty()) {
            return false;
        }
        if (!prevFluid.getFluid().equals(nextFluid.getFluid())) {
            return false;
        }
        // Identical flowing state = no meaningful fluid change.
        return prevFluid.equals(nextFluid);
    }

    public static String describe(BlockState state) {
        if (state == null) {
            return "?";
        }
        String text = state.toString();
        int start = text.indexOf("Block{");
        if (start >= 0) {
            text = text.substring(start + 6);
            int end = text.indexOf('}');
            if (end > 0) {
                text = text.substring(0, end);
            }
        }
        return text;
    }
}
