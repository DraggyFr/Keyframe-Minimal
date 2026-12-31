package org.polyfrost.keyframe.mixin;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.polyfrost.keyframe.playback.Keyframe;
import org.polyfrost.keyframe.recording.Recorder;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/**
 * Hides replay-only rod and pearl overlays without removing vanilla stack counts.
 * Both item-decoration overloads are covered because container screens and the HUD
 * can reach different overloads. Only the decoration pass receives the neutral stack.
 */
@Mixin(value = GuiGraphics.class, priority = 2000)
abstract class Mixin_GuiGraphics_GrappleCooldown_Recording {
	@ModifyVariable(
		method = "renderItemDecorations(Lnet/minecraft/client/gui/Font;Lnet/minecraft/world/item/ItemStack;II)V",
		at = @At("HEAD"),
		argsOnly = true,
		ordinal = 0
	)
	private ItemStack keyframe$hideReplayRodAndPearlOverlays(ItemStack stack) {
		return keyframe$replaceReplayOverlayStack(stack);
	}

	@ModifyVariable(
		method = "renderItemDecorations(Lnet/minecraft/client/gui/Font;Lnet/minecraft/world/item/ItemStack;IILjava/lang/String;)V",
		at = @At("HEAD"),
		argsOnly = true,
		ordinal = 0
	)
	private ItemStack keyframe$hideReplayRodAndPearlOverlaysWithCount(ItemStack stack) {
		return keyframe$replaceReplayOverlayStack(stack);
	}

	@Unique
	private ItemStack keyframe$replaceReplayOverlayStack(ItemStack stack) {
		if (!(Recorder.INSTANCE.getWriting() || Keyframe.INSTANCE.getPreviewing() || Keyframe.INSTANCE.getExporting())) return stack;
		if (stack.is(Items.FISHING_ROD) || stack.is(Items.ENDER_PEARL)) {
			return new ItemStack(Items.STONE, stack.getCount());
		}
		return stack;
	}
}
