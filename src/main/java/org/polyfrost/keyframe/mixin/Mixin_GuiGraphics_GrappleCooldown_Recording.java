package org.polyfrost.keyframe.mixin;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.polyfrost.keyframe.export.Export;
import org.polyfrost.keyframe.playback.Keyframe;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/**
 * Removes third-party item decorations from replay renders without changing the
 * live item stack or icon. The vanilla decoration pass receives a neutral stack
 * with the original count, so normal stack counts remain visible.
 */
@Mixin(value = GuiGraphics.class, priority = 2000)
abstract class Mixin_GuiGraphics_GrappleCooldown_Recording {
	@ModifyVariable(
		method = "method_51431",
		at = @At("HEAD"),
		argsOnly = true,
		ordinal = 0,
		remap = false
	)
	private ItemStack keyframe$hideReplayRodAndPearlOverlays(ItemStack stack) {
		return keyframe$replaceReplayOverlayStack(stack);
	}

	@ModifyVariable(
		method = "method_51432",
		at = @At("HEAD"),
		argsOnly = true,
		ordinal = 0,
		remap = false
	)
	private ItemStack keyframe$hideReplayRodAndPearlOverlaysWithCount(ItemStack stack) {
		return keyframe$replaceReplayOverlayStack(stack);
	}

	@Unique
	private ItemStack keyframe$replaceReplayOverlayStack(ItemStack stack) {
		if (!keyframe$isReplayRender()) return stack;
		if (stack.is(Items.FISHING_ROD) || stack.is(Items.ENDER_PEARL)) {
			return new ItemStack(Items.STONE, stack.getCount());
		}
		return stack;
	}

	@Unique
	private boolean keyframe$isReplayRender() {
		return Keyframe.INSTANCE.getPreviewing()
			|| Keyframe.INSTANCE.getExporting()
			|| Export.getActive()
			|| Export.isExportRenderPassActive();
	}
}
