package org.polyfrost.keyframe.mixin;

import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.polyfrost.keyframe.recording.Recorder;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

@Mixin(GuiGraphics.class)
abstract class Mixin_GuiGraphics_GrappleCooldown_Recording {
	@ModifyVariable(method = "renderItemDecorations", at = @At(value = "STORE"), ordinal = 0)
	private float keyframe$hideVanillaRodCooldown(float progress, @Local(argsOnly = true) ItemStack stack) {
		return Recorder.INSTANCE.getWriting() && stack.is(Items.FISHING_ROD) ? 0f : progress;
	}
}
