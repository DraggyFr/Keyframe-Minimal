package org.polyfrost.keyframe.mixin;

//? if 1.8.9 {
/*import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.components.Button;
import org.polyfrost.keyframe.editor.Editor;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(TitleScreen.class)
abstract class Mixin_TitleScreen_Editor extends Screen {
	@Unique
	private static final int EDIT_BUTTON = 0x4B46;

	@Inject(method = "init", at = @At("TAIL"))
	private void keyframe$addEditButton(CallbackInfo ci) {
		this.buttons.add(new Button(EDIT_BUTTON, 4, 4, 60, 20, "Edit"));
	}

	@Inject(method = "buttonClicked", at = @At("HEAD"))
	private void keyframe$openEditor(Button button, CallbackInfo ci) {
		if (button.id == EDIT_BUTTON) Editor.INSTANCE.open();
	}
}
*///?}

//? if >=1.21.1 {
import net.minecraft.network.chat.Component;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import org.polyfrost.keyframe.editor.Editor;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(TitleScreen.class)
abstract class Mixin_TitleScreen_Editor extends Screen {
	protected Mixin_TitleScreen_Editor(Component title) {
		super(title);
	}

	@Inject(method = "init", at = @At("TAIL"))
	private void keyframe$addDiamondButton(CallbackInfo ci) {
		int modsY = this.children().stream()
			.filter(Button.class::isInstance)
			.map(Button.class::cast)
			.filter(button -> button.getMessage().getString().equalsIgnoreCase("Mods"))
			.mapToInt(Button::getY)
			.findFirst()
			.orElse(this.height / 4 + 48);
		this.addRenderableWidget(Button.builder(Component.literal("◆"), button -> Editor.INSTANCE.open())
			.bounds(this.width / 2 + 104, modsY, 20, 20)
			.build());
	}
}
//?}
