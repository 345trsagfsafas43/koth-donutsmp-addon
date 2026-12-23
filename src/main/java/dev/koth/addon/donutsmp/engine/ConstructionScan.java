package dev.koth.addon.donutsmp.engine;

import java.util.Set;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.registry.tag.BlockTags;
import net.minecraft.world.chunk.ChunkSection;

/**
 * Purxiy BypassTracker idea, detection half only: counts construction blocks below a ceiling in a
 * chunk section and vetoes natural uniform sections. A deepslate-only section is geology; a section
 * holding placed material (obsidian, stone bricks, storage, spawners) below the ceiling is a base
 * candidate. Pure counting over BlockStates so the veto logic is unit-testable without a world.
 */
public final class ConstructionScan {
    /** Reference-state ids (Registries.BLOCK raw ids) of veto material: uniform sections of this are natural. */
    public static final Set<Block> VETO_BLOCKS = Set.of(Blocks.DEEPSLATE, Blocks.STONE);

    /** Placed-material blocks. Deliberately a small, sure set; widen only with live evidence. */
    public static final Set<Block> CONSTRUCTION_BLOCKS = Set.of(
            Blocks.OBSIDIAN,
            Blocks.CRYING_OBSIDIAN,
            Blocks.STONE_BRICKS,
            Blocks.MOSSY_STONE_BRICKS,
            Blocks.CRACKED_STONE_BRICKS,
            Blocks.CHISELED_STONE_BRICKS,
            Blocks.DEEPSLATE_BRICKS,
            Blocks.POLISHED_BLACKSTONE_BRICKS,
            Blocks.CRACKED_POLISHED_BLACKSTONE_BRICKS,
            Blocks.IRON_BLOCK,
            Blocks.GOLD_BLOCK,
            Blocks.DIAMOND_BLOCK,
            Blocks.RAW_IRON_BLOCK,
            Blocks.RAW_GOLD_BLOCK,
            Blocks.CHEST,
            Blocks.BARREL,
            Blocks.ENDER_CHEST,
            Blocks.SPAWNER,
            Blocks.TRIAL_SPAWNER
    );

    private ConstructionScan() {
    }

    public static boolean isConstruction(BlockState state) {
        if (state == null) {
            return false;
        }
        Block block = state.getBlock();
        if (VETO_BLOCKS.contains(block)) {
            return false;
        }
        if (CONSTRUCTION_BLOCKS.contains(block)) {
            return true;
        }
        // Any shulker box (all 16 colours) is placed storage.
        return block.getTranslationKey().contains("shulker_box");
    }

    public static boolean isVeto(BlockState state) {
        return state != null && VETO_BLOCKS.contains(state.getBlock());
    }

    /**
     * Counts construction blocks in one section and applies the veto: a section that is entirely
     * veto material (4096 deepstate/stone) is natural geology however the count reads. Returns the
     * construction count, or 0 when vetoed / empty / null.
     */
    public static int countConstruction(BlockState[] states) {
        if (states == null || states.length == 0) {
            return 0;
        }
        int construction = 0;
        int veto = 0;
        int present = 0;
        for (BlockState state : states) {
            if (state == null || state.isAir()) {
                continue;
            }
            present++;
            if (isVeto(state)) {
                veto++;
            } else if (isConstruction(state)) {
                construction++;
            }
        }
        if (present > 0 && veto == present) {
            return 0;
        }
        return construction;
    }

    /** Section form of {@link #countConstruction(BlockState[])} over Yarn paletted containers. */
    public static int countConstruction(ChunkSection section) {
        if (section == null) {
            return 0;
        }
        int[] construction = {0};
        int[] veto = {0};
        int[] present = {0};
        section.getBlockStateContainer().count((state, count) -> {
            if (state == null || state.isAir()) {
                return;
            }
            present[0] += count;
            if (isVeto(state)) {
                veto[0] += count;
            } else if (isConstruction(state)) {
                construction[0] += count;
            }
        });
        if (present[0] > 0 && veto[0] == present[0]) {
            return 0;
        }
        return construction[0];
    }

    /** True when the section holds at least {@code minConstruction} non-veto construction blocks. */
    public static boolean isConstructionSection(ChunkSection section, int minConstruction) {
        return countConstruction(section) >= Math.max(1, minConstruction);
    }

    public static boolean isLeaves(BlockState state) {
        return state != null && state.isIn(BlockTags.LEAVES);
    }
}
