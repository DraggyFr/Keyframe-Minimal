package org.polyfrost.keyframe.mixin;

//? if >=26.3 {
/*import net.minecraft.client.renderer.FirstPersonHandsAndItemsRenderer;
*///?} elif >1.8.9 {
import net.minecraft.client.renderer.ItemInHandRenderer;
//?} else
//import net.minecraft.client.render.ItemInHandRenderer;
import org.polyfrost.keyframe.export.Export;
import org.polyfrost.keyframe.playback.Keyframe;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

//? if >=26.3 {
/*@Mixin(FirstPersonHandsAndItemsRenderer.class)
*///?} else
@Mixin(ItemInHandRenderer.class)
abstract class Mixin_ItemInHandRenderer_Export {
	//? if >=26.2 {
	/*@Inject(method = "submitHandsWithItems", at = @At("HEAD"), cancellable = true)
	*///?} elif >1.8.9 {
	@Inject(method = "renderHandsWithItems", at = @At("HEAD"), cancellable = true)
	//?} else
	//@Inject(method = "renderInFirstPerson", at = @At("HEAD"), cancellable = true)
	private void keyframe$hideHand(CallbackInfo ci) {
		if (!Export.renderHand()) ci.cancel();
	}

	// Slow replay advances only a fraction of a recorded tick per client tick.
	// Feed first-person animation interpolation that same fractional replay time.
	//? if >=1.21.1 <1.21.11 {
	@ModifyVariable(method = "renderHandsWithItems", at = @At("HEAD"), argsOnly = true, ordinal = 0)
	private float keyframe$slowMotionHandPartial(float partialTick) {
		if (!Keyframe.INSTANCE.getPreviewing() || !Keyframe.INSTANCE.getPlaying()) return partialTick;
		float rate = Keyframe.INSTANCE.getClipSpeed() * Keyframe.INSTANCE.getSpeed();
		if (rate >= 1f) return partialTick;
		return (float) Math.clamp(Keyframe.INSTANCE.time(partialTick) - Keyframe.INSTANCE.getTick(), 0.0, 1.0);
	}
	//?}
}
