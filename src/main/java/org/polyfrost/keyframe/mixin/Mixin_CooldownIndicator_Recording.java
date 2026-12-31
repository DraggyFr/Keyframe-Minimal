package org.polyfrost.keyframe.mixin;

import org.polyfrost.keyframe.playback.Keyframe;
import org.polyfrost.keyframe.recording.Recorder;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Pseudo
@Mixin(targets = "com.wildpvp.cooldownindicator.mixin.DrawContextMixin", remap = false)
abstract class Mixin_CooldownIndicator_Recording {
	@Inject(method = "onDrawStackOverlayHead", at = @At("HEAD"), cancellable = true, remap = false)
	private void keyframe$hideCooldownIndicatorDuringReplay(CallbackInfo ci) {
		if (Recorder.INSTANCE.getWriting() || Keyframe.INSTANCE.getPreviewing() || Keyframe.INSTANCE.getExporting()) ci.cancel();
	}
}
