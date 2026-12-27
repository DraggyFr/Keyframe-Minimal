package org.polyfrost.keyframe.mixin;

//? if >1.8.9 {
import com.mojang.blaze3d.platform.Window;
import org.polyfrost.keyframe.export.Export;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import com.llamalad7.mixinextras.injector.ModifyReturnValue;

@Mixin(Window.class)
abstract class Mixin_Window_Export {
	@Shadow
	public abstract int getHeight();

	@ModifyVariable(method = "calculateScale", at = @At("HEAD"), argsOnly = true, ordinal = 0)
	private int keyframe$normalizeGuiScale(int guiScale) {
		return Export.guiScale(guiScale, this.getHeight());
	}

	// Dynamic FPS and similar background throttlers consult Window.isActive().
	// Report the window as active only for the lifetime of a Keyframe export.
	@ModifyReturnValue(method = "isActive()Z", at = @At("RETURN"))
	private boolean keyframe$keepExportActive(boolean active) {
		return active || Export.getActive();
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
