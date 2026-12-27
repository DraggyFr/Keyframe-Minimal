package org.polyfrost.keyframe.mixin;

//? if >1.8.9 {
//? if <26.3 {
import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyboardHandler;
//? if >=1.21.11
//import net.minecraft.client.input.KeyEvent;
import org.polyfrost.keyframe.playback.Keyframe;
import org.polyfrost.keyframe.export.Export;
import org.polyfrost.keyframe.editor.EditorExport;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(KeyboardHandler.class)
abstract class Mixin_KeyboardHandler_Core {
	@Inject(method = "keyPress", at = @At("HEAD"), cancellable = true)
	//? if >=1.21.11 {
	/*private void keyframe$gateKey(long handle, int action, KeyEvent event, CallbackInfo ci) {
		if (!Keyframe.INSTANCE.getBlocksInput()) return;
		if (action == InputConstants.PRESS && event.key() == InputConstants.KEY_ESCAPE) {
			if (!Export.getBusy()) Keyframe.INSTANCE.stop();
			ci.cancel();
			return;
		}
		ci.cancel();
	}
	*///?} else {
	private void keyframe$gateKey(long handle, int key, int scancode, int action, int modifiers, CallbackInfo ci) {
		if (!Keyframe.INSTANCE.getBlocksInput()) return;
		if (Export.getActive() && EditorExport.INSTANCE.overlayVisible() && key == InputConstants.KEY_F11) return;
		if (action == InputConstants.PRESS && key == InputConstants.KEY_ESCAPE) {
			if (!Export.getActive()) Keyframe.INSTANCE.stop();
			ci.cancel();
			return;
		}
		ci.cancel();
	}
	//?}

	@Inject(method = {"charTyped"}, at = @At("HEAD"), cancellable = true)
	private void keyframe$gateText(CallbackInfo ci) {
		if (Keyframe.INSTANCE.getBlocksInput()) ci.cancel();
	}
}
//?}
//?}
