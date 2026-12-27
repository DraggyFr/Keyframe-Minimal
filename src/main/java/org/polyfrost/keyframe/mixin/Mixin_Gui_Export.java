package org.polyfrost.keyframe.mixin;

//? if >1.8.9 {
import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
//? if <26.1
import net.minecraft.client.Minecraft;
//? if >=26.2 {
/*import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.Hud;
*///?} else {
import net.minecraft.client.gui.Gui;
import net.minecraft.client.renderer.GameRenderer;
//?}
import net.minecraft.client.gui.GuiGraphics;
import org.polyfrost.keyframe.export.Export;
import org.polyfrost.keyframe.editor.EditorScreen;
import net.minecraft.client.gui.screens.Screen;
import org.polyfrost.keyframe.playback.Keyframe;
import org.polyfrost.keyframe.playback.ScreenReplay;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

//? if >=26.2 {
/*@Mixin(Gui.class)
*///?} else
@Mixin(GameRenderer.class)
public abstract class Mixin_Gui_Export {
	//? if >=26.2 {
	/*@WrapWithCondition(
		method = "extractRenderState(Lnet/minecraft/client/DeltaTracker;ZZ)V",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/Hud;renderDebugOverlay(Lnet/minecraft/client/gui/GuiGraphics;)V")
	)
	private boolean keyframe$renderDebugOverlay(Hud hud, GuiGraphics graphics) {
		return Export.renderHud() && !Keyframe.INSTANCE.getPreviewing();
	}
	*///?} else {
	//? if >=1.21.11 {
	/*@WrapWithCondition(
		method = "render(Lnet/minecraft/client/DeltaTracker;Z)V",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/Gui;renderDebugOverlay(Lnet/minecraft/client/gui/GuiGraphics;)V")
	)
	private boolean keyframe$renderDebugOverlay(Gui gui, GuiGraphics graphics) {
		return Export.renderHud() && !Keyframe.INSTANCE.getPreviewing();
	}
	*///?}
	//?}

	//? if <26.1 {
	@WrapWithCondition(
		method = "render(Lnet/minecraft/client/DeltaTracker;Z)V",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/client/Minecraft;pauseGame(Z)V")
	)
	private boolean keyframe$pauseGame(Minecraft minecraft, boolean suppressPauseMenu) {
		return !Export.getActive();
	}
	//?}

	@WrapWithCondition(
		//? if >=26.2 {
		/*method = "extractRenderState(Lnet/minecraft/client/DeltaTracker;ZZ)V",
		*///?} else
		method = "render(Lnet/minecraft/client/DeltaTracker;Z)V",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/screens/Screen;renderWithTooltip(Lnet/minecraft/client/gui/GuiGraphics;IIF)V")
	)
	//? if >=26.4 {
	/*private boolean keyframe$hideScreenInFreeCamera(Screen screen, GuiGraphics graphics) {
	*///?} else
	private boolean keyframe$hideScreenInFreeCamera(Screen screen, GuiGraphics graphics, int mouseX, int mouseY, float delta) {
		// The editor is the export control surface while a replay is rendered
		// with the free camera. Keep that one screen visible, but capture the
		// clean frame immediately before it is drawn (see below).
		return ScreenReplay.INSTANCE.showsReplayedScreen() || (Export.getActive() && screen instanceof EditorScreen);
	}

	//? if >=1.21.1 <1.21.11 {
	@Inject(
		method = "render(Lnet/minecraft/client/DeltaTracker;Z)V",
		at = @At(
			value = "INVOKE",
			target = "Lnet/minecraft/client/gui/screens/Screen;renderWithTooltip(Lnet/minecraft/client/gui/GuiGraphics;IIF)V"
		)
	)
	private void keyframe$captureBeforeEditorOverlay(CallbackInfo ci) {
		if (Export.getActive() && Minecraft.getInstance().screen instanceof EditorScreen) {
			Export.beginCaptureFrame();
			try {
				Export.captureBeforeEditorOverlay();
			} finally {
				Export.endCaptureFrame();
			}
		}
	}
	//?}
}
//?}
