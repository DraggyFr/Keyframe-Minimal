package org.polyfrost.keyframe.mixin;

//? if >=1.21.1 && <1.21.11 {
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import org.polyfrost.keyframe.KeyframeMod;
import org.polyfrost.keyframe.playback.ScreenReplay;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Screen.class)
abstract class Mixin_Screen_ScreenState {
	@Inject(method = "renderBackground(Lnet/minecraft/client/gui/GuiGraphics;IIF)V", at = @At("HEAD"), cancellable = true)
	private void keyframe$removeReplayContainerDim(GuiGraphics graphics, int mouseX, int mouseY, float partialTick, CallbackInfo ci) {
		if (KeyframeMod.isStartupReady() && ScreenReplay.INSTANCE.suppressContainerBackground((Screen) (Object) this)) ci.cancel();
	}

	@Inject(method = "renderWithTooltip(Lnet/minecraft/client/gui/GuiGraphics;IIF)V", at = @At("TAIL"))
	private void keyframe$renderCursorAtScreenTail(GuiGraphics graphics, int mouseX, int mouseY, float partialTick, CallbackInfo ci) {
		if (!KeyframeMod.isStartupReady()) return;
		ScreenReplay.INSTANCE.drawCursorAtRenderTail((Screen) (Object) this, graphics);
	}
}
//?}

//? if 1.8.9 {
/*import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import org.polyfrost.keyframe.playback.ScreenWidgets;
import org.polyfrost.keyframe.playback.WidgetTracker;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

@Mixin(Screen.class)
abstract class Mixin_Screen_ScreenState implements ScreenWidgets {
	@Unique
	private final List<Object> keyframe$widgets = new ArrayList<>();

	@Override
	public List<Object> keyframe$getWidgets() {
		return keyframe$widgets;
	}

	@WrapMethod(method = "init(Lnet/minecraft/client/Minecraft;II)V")
	private void keyframe$trackWidgets(Minecraft minecraft, int width, int height, Operation<Void> original) {
		WidgetTracker.init((Screen) (Object) this, () -> original.call(minecraft, width, height));
	}
}
*///?}
