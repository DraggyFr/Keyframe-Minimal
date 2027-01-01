package org.polyfrost.keyframe.mixin;

//? if >1.8.9 {
//? if <26.1 {
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.renderer.GameRenderer;
import org.polyfrost.keyframe.KeyframeMod;
import org.polyfrost.keyframe.camera.ViewCapture;
import org.polyfrost.keyframe.playback.FreeCamera;
import org.polyfrost.keyframe.playback.Keyframe;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(GameRenderer.class)
abstract class Mixin_GameRenderer_Puppet {
	@Inject(method = "renderLevel", at = @At("HEAD"), cancellable = true)
	private void keyframe$skipWorldRenderDuringCheckpointBake(CallbackInfo ci) {
		if (KeyframeMod.isStartupReady() && Keyframe.INSTANCE.getBaking()) ci.cancel();
	}

	//? if >=1.21.11 {
	/*@ModifyExpressionValue(method = "renderLevel", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/GameRenderer;getFov(Lnet/minecraft/client/Camera;FZ)F", ordinal = 0))
	private float keyframe$fov(float fov) {
		return ViewCapture.fov(fov);
	}
	*///?} else {
	@ModifyExpressionValue(method = "renderLevel", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/GameRenderer;getFov(Lnet/minecraft/client/Camera;FZ)D", ordinal = 0))
	private double keyframe$fov(double fov) {
		return !KeyframeMod.isStartupReady() || Keyframe.INSTANCE.getFastSeeking() ? fov : ViewCapture.fov((float) fov);
	}
	//?}

	@WrapWithCondition(method = "renderLevel", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/GameRenderer;bobHurt(Lcom/mojang/blaze3d/vertex/PoseStack;F)V"))
	private boolean keyframe$steadyHurt(GameRenderer renderer, PoseStack poseStack, float partialTick) {
		return !KeyframeMod.isStartupReady() || (FreeCamera.INSTANCE.getCurrent() == null && !Keyframe.INSTANCE.getFastSeeking());
	}

	@WrapWithCondition(method = "renderLevel", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/GameRenderer;bobView(Lcom/mojang/blaze3d/vertex/PoseStack;F)V"))
	private boolean keyframe$steadyBob(GameRenderer renderer, PoseStack poseStack, float partialTick) {
		return !KeyframeMod.isStartupReady() || FreeCamera.INSTANCE.getCurrent() == null;
	}
}
//?}
//?}
