package net.paulem.epitaph.neoforge.loop;

import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;
import java.util.List;

public record NeoForgeBlockSnapshot(BlockState state, List<ItemStack> contents) {}
