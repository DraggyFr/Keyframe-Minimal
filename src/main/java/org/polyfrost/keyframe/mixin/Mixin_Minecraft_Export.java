package org.polyfrost.keyframe.mixin;

//? if >1.8.9 {
import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
//? if >=26.2 {
/*import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.systems.CommandEncoder;
import com.mojang.blaze3d.systems.GpuSurface;
import com.mojang.blaze3d.textures.GpuTextureView;
*///?} else
import net.minecraft.client.Minecraft;
import org.polyfrost.keyframe.KeyframeMod;
import org.polyfrost.keyframe.editor.EditorScreen;
import org.polyfrost.keyframe.export.Export;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Minecraft.class)
public abstract class Mixin_Minecraft_Export {
	@Inject(method = "resizeDisplay()V", at = @At("HEAD"), cancellable = true)
	private void keyframe$keepExportDisplaySize(CallbackInfo ci) {
		if (KeyframeMod.isStartupReady() && Export.isExportRenderPassActive()) ci.cancel();
	}

	@Inject(
		method = "runTick(Z)V",
		//? if >=26.2 {
		/*at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/LevelRenderer;endFrame()V", shift = At.Shift.AFTER)
		*///?} elif >=1.21.11 {
		/*at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/platform/Window;updateDisplay(Lcom/mojang/blaze3d/TracyFrameCapture;)V", shift = At.Shift.AFTER)
		*///?} else
		at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/platform/Window;updateDisplay()V", shift = At.Shift.BEFORE)
	)
	private void keyframe$readback(CallbackInfo ci) {
		if (!KeyframeMod.isStartupReady()) return;
		Export.endFrame();
	}

	@WrapWithCondition(
		method = "runTick(Z)V",
		at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/systems/RenderSystem;limitDisplayFPS(I)V")
	)
	private boolean keyframe$limitDisplayFps(int framerateLimit) {
		return !KeyframeMod.isStartupReady() || (!Export.getActive() && !(Minecraft.getInstance().screen instanceof EditorScreen));
	}

	//? if >=26.1 {
	/*@WrapWithCondition(
		method = "pauseIfInactive()V",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/client/Minecraft;pauseGame(Z)V")
	)
	private boolean keyframe$pauseGame(Minecraft minecraft, boolean suppressPauseMenu) {
		return !Export.getActive();
	}
	*///?}
}
//?}
