package org.polyfrost.keyframe.mixin;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.polyfrost.keyframe.playback.Keyframe;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/**
 * Hides replay-only rod and pearl overlays without removing the vanilla stack count.
 * Only the decoration pass receives the neutral stack; the rendered item icon and
 * the live hotbar are left untouched.
 */
@Mixin(value = GuiGraphics.class, priority = 2000)
abstract class Mixin_GuiGraphics_GrappleCooldown_Recording {
	@ModifyVariable(
		method = "renderItemDecorations",
		at = @At("HEAD"),
		argsOnly = true,
		ordinal = 0
	)
	private ItemStack keyframe$hideReplayRodAndPearlOverlays(ItemStack stack) {
		if (!(Keyframe.INSTANCE.getPreviewing() || Keyframe.INSTANCE.getExporting())) return stack;
		if (stack.is(Items.FISHING_ROD) || stack.is(Items.ENDER_PEARL)) {
			return new ItemStack(Items.STONE, stack.getCount());
		}
		return stack;
	}
}
