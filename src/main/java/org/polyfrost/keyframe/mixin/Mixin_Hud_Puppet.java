package org.polyfrost.keyframe.mixin;

//? if >1.8.9 {
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
//? if >=26.2 {
/*import net.minecraft.client.gui.Hud;
*///?} else
import net.minecraft.client.gui.Gui;
import org.polyfrost.keyframe.KeyframeMod;
import org.polyfrost.keyframe.playback.Puppet;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

//? if >=26.2 {
/*@Mixin(Hud.class)
*///?} else
@Mixin(Gui.class)
abstract class Mixin_Hud_Puppet {
	// This shadow is a field owned by Minecraft's HUD and is accessed through the Mixin transformation at runtime.
	@SuppressWarnings("UnusedVariable")
	@Shadow
	private long healthBlinkTime;

	@ModifyExpressionValue(
		//? if >=1.21.11 {
		/*method = {"renderPlayerHealth", "renderAirBubbles", "renderFood"},
		*///?} else
		method = {"renderPlayerHealth", "renderFood"},
		//? if >=26.2 {
		/*at = @At(value = "FIELD", target = "Lnet/minecraft/client/gui/Hud;tickCount:I", opcode = Opcodes.GETFIELD)
		*///?} else
		at = @At(value = "FIELD", target = "Lnet/minecraft/client/gui/Gui;tickCount:I", opcode = Opcodes.GETFIELD)
	)
	private int keyframe$recordedGuiTicks(int tickCount) {
		return KeyframeMod.isStartupReady() ? Puppet.INSTANCE.guiTicks(tickCount) : tickCount;
	}

	@Inject(method = "onDisconnected", at = @At("TAIL"))
	private void keyframe$forgetHealthBlink(CallbackInfo ci) {
		if (!KeyframeMod.isStartupReady()) return;
		this.healthBlinkTime = 0L;
	}
}
//?}
