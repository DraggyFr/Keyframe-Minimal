package org.polyfrost.keyframe.mixin;

import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.polyfrost.keyframe.playback.Keyframe;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Stops replay-only item decorations before third-party overlay injections run.
 * The normal live hotbar remains untouched.
 */
@Mixin(value = GuiGraphics.class, priority = 2000)
abstract class Mixin_GuiGraphics_GrappleCooldown_Recording {
	@Inject(method = "renderItemDecorations", at = @At("HEAD"), cancellable = true)
	private void keyframe$skipReplayRodAndPearlDecorations(
		CallbackInfo ci,
		@Local(argsOnly = true) ItemStack stack
	) {
		if (!(Keyframe.INSTANCE.getPreviewing() || Keyframe.INSTANCE.getExporting())) return;
		if (stack.is(Items.FISHING_ROD) || stack.is(Items.ENDER_PEARL)) ci.cancel();
	}
}
