package org.polyfrost.keyframe.mixin;

//? if >1.8.9 {
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.client.DeltaTracker;
//? if >=26.2 {
/*import net.minecraft.client.gui.Gui;
*///?} else
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import org.polyfrost.keyframe.KeyframeMod;
import org.polyfrost.keyframe.playback.CursorSample;
import org.polyfrost.keyframe.editor.Editor;
import org.polyfrost.keyframe.editor.EditorScreen;
import org.polyfrost.keyframe.export.Export;
import org.polyfrost.keyframe.playback.Keyframe;
import org.polyfrost.keyframe.recording.Recorder;
import org.polyfrost.keyframe.playback.ScreenReplay;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

//? if >=26.2 {
/*@Mixin(Gui.class)
*///?} else
@Mixin(GameRenderer.class)
abstract class Mixin_Gui_Cursor {
	//? if >=26.2 {
	/*@Inject(method = "setScreen", at = @At("RETURN"))
	private void keyframe$writeScreen(CallbackInfo ci) {
		Recorder.INSTANCE.writeScreen();
	}
	*///?}

	@WrapOperation(
		//? if >=26.2 {
		/*method = "extractRenderState(Lnet/minecraft/client/DeltaTracker;ZZ)V",
		*///?} else
		method = "render(Lnet/minecraft/client/DeltaTracker;Z)V",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/screens/Screen;renderWithTooltip(Lnet/minecraft/client/gui/GuiGraphics;IIF)V")
	)
	//? if >=26.4 {
	/*private void keyframe$replayCursor(Screen screen, GuiGraphics graphics, Operation<Void> original, @Local(argsOnly = true) DeltaTracker deltaTracker) {
	*///?} else
	private void keyframe$replayCursor(Screen screen, GuiGraphics graphics, int mouseX, int mouseY, float delta, Operation<Void> original, @Local(argsOnly = true) DeltaTracker deltaTracker) {
		if (!KeyframeMod.isStartupReady()) {
			original.call(screen, graphics, mouseX, mouseY, delta);
			return;
		}
		Recorder.INSTANCE.writeCursor(deltaTracker);
		CursorSample cursor = Editor.INSTANCE.getPreloading() || ScreenReplay.INSTANCE.previewsChat() ? null : ScreenReplay.INSTANCE.cursor(deltaTracker, graphics);
		if ((cursor == null || Keyframe.INSTANCE.getExporting()) && !Editor.INSTANCE.getPreloading()) {
			ScreenReplay.INSTANCE.extractPreview(graphics, deltaTracker);
			ScreenReplay.INSTANCE.extractPreviewDebugOverlay(graphics);
			ScreenReplay.INSTANCE.extractPreviewToasts(graphics);
		}

		// This wrapper runs after world/HUD rendering and replay-screen extraction,
		// but before the live EditorScreen (and ExportStatusPanel) is drawn.
		if (Export.getActive()) {
			// Submit replayed screen/HUD draws before reading the clean export frame.
			graphics.flush();
			try {
				Export.beginCaptureFrame();
				try {
					Export.captureBeforeEditorOverlay();
				} finally {
					Export.endCaptureFrame();
				}
			} finally {
				Export.restoreWindowForUi();
			}
		}

		if (cursor == null) {
			//? if >=26.4 {
			/*original.call(screen, graphics);
			*///?} else
			original.call(screen, graphics, mouseX, mouseY, delta);
		} else {
			ScreenReplay.INSTANCE.aim(screen, graphics, cursor);
			try {
				//? if >=26.4 {
				/*ScreenReplay.INSTANCE.withMouse(graphics, cursor.getMouseX(), cursor.getMouseY(), () -> original.call(screen, graphics));
				*///?} else
				original.call(screen, graphics, cursor.getMouseX(), cursor.getMouseY(), delta);
			} catch (RuntimeException e) {
				ScreenReplay.INSTANCE.drop(e);
			}
			ScreenReplay.INSTANCE.drawCursor(graphics, cursor);
		}
	}
}
//?}
