package org.polyfrost.keyframe.mixin;

//? if >1.8.9 {
import com.mojang.blaze3d.platform.Window;
import org.polyfrost.keyframe.export.Export;
import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Window.class)
abstract class Mixin_Window_Export {
	@Shadow
	public abstract int getHeight();

	@Inject(method = "toggleFullScreen", at = @At("HEAD"), cancellable = true)
	private void keyframe$lockFullscreenDuringExport(CallbackInfo ci) {
		if (Export.isFullscreenLocked()) ci.cancel();
	}



	@ModifyReturnValue(method = "getWidth", at = @At("RETURN"))
	private int keyframe$lockExportWidth(int width) {
		int exportWidth = Export.exportWidth();
		return Export.isExportRenderPassActive() && exportWidth > 0 ? exportWidth : width;
	}

	@ModifyReturnValue(method = "getHeight", at = @At("RETURN"))
	private int keyframe$lockExportHeight(int height) {
		int exportHeight = Export.exportHeight();
		return Export.isExportRenderPassActive() && exportHeight > 0 ? exportHeight : height;
	}

	@ModifyVariable(method = "calculateScale", at = @At("HEAD"), argsOnly = true, ordinal = 0)
	private int keyframe$keepLiveWindowGuiScale(int guiScale) {
		return Export.guiScale(guiScale, Export.isExportRenderPassActive() ? Export.exportHeight() : this.getHeight());
	}
}
//?} else {
/*import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import net.minecraft.client.Minecraft;
import net.minecraft.client.render.Window;
import org.polyfrost.keyframe.export.Export;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(Window.class)
abstract class Mixin_Window_Export {
	@ModifyExpressionValue(method = "<init>", at = @At(value = "FIELD", target = "Lnet/minecraft/client/Options;guiScale:I"))
	private int keyframe$normalizeGuiScale(int guiScale) {
		return Export.guiScale(guiScale, Minecraft.getInstance().height);
	}
}
*///?}
