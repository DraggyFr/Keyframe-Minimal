package org.polyfrost.keyframe.mixin;

//? if >1.8.9 {
import com.mojang.blaze3d.platform.Window;
import org.polyfrost.keyframe.export.Export;
import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

@Mixin(Window.class)
abstract class Mixin_Window_Export implements WindowAccessor {
	@Shadow
	public abstract int getHeight();

	@Accessor("width") public abstract int keyframeGetWidth();
	@Mutable @Accessor("width") public abstract void keyframeSetWidth(int width);

	@Accessor("height") public abstract int keyframeGetHeight();
	@Mutable @Accessor("height") public abstract void keyframeSetHeight(int height);

	@Accessor("framebufferWidth") public abstract int keyframeGetFramebufferWidth();
	@Mutable @Accessor("framebufferWidth") public abstract void keyframeSetFramebufferWidth(int width);

	@Accessor("framebufferHeight") public abstract int keyframeGetFramebufferHeight();
	@Mutable @Accessor("framebufferHeight") public abstract void keyframeSetFramebufferHeight(int height);

	@Accessor("guiScaledWidth") public abstract int keyframeGetGuiScaledWidth();
	@Mutable @Accessor("guiScaledWidth") public abstract void keyframeSetGuiScaledWidth(int width);

	@Accessor("guiScaledHeight") public abstract int keyframeGetGuiScaledHeight();
	@Mutable @Accessor("guiScaledHeight") public abstract void keyframeSetGuiScaledHeight(int height);

	@Accessor("guiScale") public abstract double keyframeGetGuiScale();
	@Mutable @Accessor("guiScale") public abstract void keyframeSetGuiScale(double scale);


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
