package org.polyfrost.keyframe.mixin;

//? if >1.8.9 {
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.client.DeltaTracker;
//? if >=26.2 {
/*import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.Hud;
import net.minecraft.client.gui.screens.Screen;
*///?} else {
import net.minecraft.client.gui.Gui;
import net.minecraft.client.renderer.GameRenderer;
//?}
import net.minecraft.client.gui.GuiGraphics;
//? if >=1.21.11 {
/*import net.minecraft.client.gui.components.toasts.ToastManager;
*///?} elif >=1.21.4 {
import net.minecraft.client.gui.components.toasts.ToastManager;
//?} else
import net.minecraft.client.gui.components.toasts.ToastComponent;
import org.polyfrost.keyframe.KeyframeMod;
import org.polyfrost.keyframe.export.Export;
import org.polyfrost.keyframe.editor.Editor;
import org.polyfrost.keyframe.playback.Keyframe;
import org.polyfrost.keyframe.playback.ScreenReplay;
import org.polyfrost.keyframe.recording.Recorder;
import org.polyfrost.keyframe.export.PreviewFrame;
import org.polyfrost.keyframe.editor.TitleOverlay;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
//? if <1.21.11
import org.polyfrost.keyframe.export.PreviewTexture;
//? if >=26.2 || <1.21.11 {
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
//?}

//? if >=26.2 {
/*@Mixin(Gui.class)
*///?} else
@Mixin(GameRenderer.class)
abstract class Mixin_Gui_Editor {
	//? if >=26.2 {
	/*@Inject(method = "setScreen", at = @At("HEAD"), cancellable = true, order = 1100)
	private void keyframe$gateScreen(Screen screen, CallbackInfo ci) {
		if (!Keyframe.INSTANCE.allowsScreen(screen)) ci.cancel();
	}

	*///?}
	//? if >=26.2 {
	/*@WrapOperation(
		method = "extractRenderState(Lnet/minecraft/client/DeltaTracker;ZZ)V",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/Hud;extractRenderState(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/client/DeltaTracker;)V")
	)
	//? if >=26.4 {
	/^private void keyframe$fitHud(Hud hud, GuiGraphics graphics, Operation<Void> original) {
		PreviewFrame.INSTANCE.fitGui(graphics, () -> {
			if (Export.renderHud()) original.call(hud, graphics);
	^///?} else {
	private void keyframe$fitHud(Hud hud, GuiGraphics graphics, DeltaTracker deltaTracker, Operation<Void> original) {
		PreviewFrame.INSTANCE.fitGui(graphics, () -> {
			if (Export.renderHud()) original.call(hud, graphics, deltaTracker);
	//?}
			TitleOverlay.extract(graphics);
		});
	}
	*///?} else {
	@WrapOperation(
		method = "render(Lnet/minecraft/client/DeltaTracker;Z)V",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/Gui;render(Lnet/minecraft/client/gui/GuiGraphics;Lnet/minecraft/client/DeltaTracker;)V")
	)
	private void keyframe$fitHud(Gui gui, GuiGraphics graphics, DeltaTracker deltaTracker, Operation<Void> original) {
		if (!KeyframeMod.isStartupReady()) {
			original.call(gui, graphics, deltaTracker);
			return;
		}
		Recorder.INSTANCE.writeCursor(deltaTracker);
		Runnable render = () -> {
			if (!Editor.INSTANCE.getPreloading() && Export.renderHud() && !ScreenReplay.INSTANCE.suppressLiveHud()) {
				if (ScreenReplay.INSTANCE.suppressChatHud()) {
					ScreenReplay.INSTANCE.withHudChatSuppressed(() -> original.call(gui, graphics, deltaTracker));
				} else {
					original.call(gui, graphics, deltaTracker);
				}
			}
			if (!Editor.INSTANCE.getPreloading()) TitleOverlay.extract(graphics);
		};
		// Export coordinates are applied only around the replay HUD. The editor
		// screen is rendered later with unchanged live Window metrics.
		//? if >=1.21.1 <1.21.11 {
		if (Export.getActive()) Export.fitHud(graphics, render);
		else PreviewFrame.INSTANCE.fitGui(graphics, render);
		//?} else {
		/*PreviewFrame.INSTANCE.fitGui(graphics, render);
		*///?}
	}
	//?}

	//? if >=26.2 {
	/*@WrapOperation(
		method = "extractRenderState(Lnet/minecraft/client/DeltaTracker;ZZ)V",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/components/toasts/ToastManager;extractRenderState(Lnet/minecraft/client/gui/GuiGraphics;)V")
	)
	private void keyframe$fitToasts(ToastManager toasts, GuiGraphics graphics, Operation<Void> original) {
	*///?} elif >=26.1 {
	/*@WrapOperation(
		method = "render(Lnet/minecraft/client/DeltaTracker;Z)V",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/components/toasts/ToastManager;extractRenderState(Lnet/minecraft/client/gui/GuiGraphics;)V")
	)
	private void keyframe$fitToasts(ToastManager toasts, GuiGraphics graphics, Operation<Void> original) {
	*///?} elif >=1.21.11 {
	/*@WrapOperation(
		method = "render(Lnet/minecraft/client/DeltaTracker;Z)V",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/components/toasts/ToastManager;render(Lnet/minecraft/client/gui/GuiGraphics;)V")
	)
	private void keyframe$fitToasts(ToastManager toasts, GuiGraphics graphics, Operation<Void> original) {
	*///?} elif >=1.21.4 {
	@WrapOperation(
		method = "render(Lnet/minecraft/client/DeltaTracker;Z)V",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/components/toasts/ToastManager;render(Lnet/minecraft/client/gui/GuiGraphics;)V")
	)
	private void keyframe$fitToasts(ToastManager toasts, GuiGraphics graphics, Operation<Void> original) {
	//?} else {
	@WrapOperation(
		method = "render(Lnet/minecraft/client/DeltaTracker;Z)V",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/components/toasts/ToastComponent;render(Lnet/minecraft/client/gui/GuiGraphics;)V")
	)
	private void keyframe$fitToasts(ToastComponent toasts, GuiGraphics graphics, Operation<Void> original) {
	//?}
		if (!KeyframeMod.isStartupReady()) {
			original.call(toasts, graphics);
			return;
		}
		if (Editor.INSTANCE.getPreloading()) return;
		if (ScreenReplay.INSTANCE.getExtractedPreviewToasts()) {
			ScreenReplay.INSTANCE.setExtractedPreviewToasts(false);
			return;
		}
		Runnable render = () -> {
			if (Export.renderHud()) original.call(toasts, graphics);
		};
		//? if >=1.21.1 <1.21.11 {
		if (Export.getActive()) Export.fitHud(graphics, render);
		else PreviewFrame.INSTANCE.fitGui(graphics, render);
		//?} else {
		/*PreviewFrame.INSTANCE.fitGui(graphics, render);
		*///?}
	}

	//? if <1.21.11 {
	@Inject(
		method = "render(Lnet/minecraft/client/DeltaTracker;Z)V",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/GameRenderer;renderLevel(Lnet/minecraft/client/DeltaTracker;)V", shift = At.Shift.AFTER)
	)
	private void keyframe$captureRecordingThumbnail(CallbackInfo ci) {
		if (!KeyframeMod.isStartupReady()) return;
		PreviewTexture.captureRecording();
		PreviewTexture.capture();
	}
	//?}
}
//?}
