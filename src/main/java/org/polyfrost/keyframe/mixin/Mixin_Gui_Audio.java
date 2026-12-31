package org.polyfrost.keyframe.mixin;

//? if >1.8.9 {
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
//? if >=26.2 {
/*import net.minecraft.client.gui.Gui;
*///?} elif >=1.21.11 {
/*import net.minecraft.client.Minecraft;
*///?}
//? if >=1.21.11 {
/*import net.minecraft.client.gui.components.toasts.ToastManager;
*///?} elif >=1.21.4 {
import net.minecraft.client.gui.components.toasts.ToastManager;
//?} else
import net.minecraft.client.gui.components.toasts.ToastComponent;
//? if <1.21.11 {
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.GameRenderer;
//?}
import org.polyfrost.keyframe.playback.LocalEvents;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

//? if >=26.2 {
/*@Mixin(Gui.class)
*///?} elif >=1.21.11 {
/*@Mixin(Minecraft.class)
*///?} else
@Mixin(GameRenderer.class)
abstract class Mixin_Gui_Audio {
	//? if >=1.21.11 {
	/*@WrapOperation(
		//? if >=26.2 {
		/^method = "update",
		^///?} else
		method = "runTick",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/components/toasts/ToastManager;update()V")
	)
	private void keyframe$markToastSounds(ToastManager toasts, Operation<Void> original) {
		LocalEvents.muted(() -> original.call(toasts));
	}
	*///?} elif >=1.21.4 {
	@WrapOperation(
		method = "render(Lnet/minecraft/client/DeltaTracker;Z)V",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/components/toasts/ToastManager;render(Lnet/minecraft/client/gui/GuiGraphics;)V")
	)
	private void keyframe$markToastSounds(ToastManager toasts, GuiGraphics graphics, Operation<Void> original) {
		LocalEvents.muted(() -> original.call(toasts, graphics));
	}
	//?} else {
	@WrapOperation(
		method = "render(Lnet/minecraft/client/DeltaTracker;Z)V",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/components/toasts/ToastComponent;render(Lnet/minecraft/client/gui/GuiGraphics;)V")
	)
	private void keyframe$markToastSounds(ToastComponent toasts, GuiGraphics graphics, Operation<Void> original) {
		LocalEvents.muted(() -> original.call(toasts, graphics));
	}
	//?}
}
//?}
