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

    public static boolean sameChange(BlockState previous, BlockState next) {
        return previous == next || previous.getBlock() == next.getBlock();
    }

    /**
     * True when the server could have produced this change from a random tick or natural growth.
     * Those changes are still useful as simulation evidence (TICK_CHANGE) but are not player edits.
     */
    public static boolean naturalTick(BlockState previous, BlockState next) {
        if (previous == null || next == null || sameChange(previous, next)) {
            return true;
        }
        Block from = previous.getBlock();
        Block to = next.getBlock();
        if (!previous.getFluidState().isEmpty() || !next.getFluidState().isEmpty()) {
            return true;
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
