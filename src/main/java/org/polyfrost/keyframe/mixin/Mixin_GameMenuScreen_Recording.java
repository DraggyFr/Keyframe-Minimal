package org.polyfrost.keyframe.mixin;

import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.polyfrost.keyframe.editor.Editor;
import org.polyfrost.keyframe.recording.Recorder;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(PauseScreen.class)
abstract class Mixin_GameMenuScreen_Recording extends Screen {
	protected Mixin_GameMenuScreen_Recording(Component title) {
		super(title);
	}

	@Inject(method = "init", at = @At("TAIL"))
	private void keyframe$addControls(CallbackInfo ci) {
		int vanillaRight = this.children().stream()
			.filter(Button.class::isInstance)
			.map(Button.class::cast)
			.mapToInt(button -> button.getX() + button.getWidth())
			.max()
			.orElse(this.width / 2 + 100);
		int firstButtonY = this.children().stream()
			.filter(Button.class::isInstance)
			.map(Button.class::cast)
			.mapToInt(Button::getY)
			.min()
			.orElse(this.height / 4 + 24);

		int buttonX = vanillaRight + 6;
		int buttonWidth = Math.min(98, this.width - buttonX - 4);
		if (buttonWidth < 48) {
			buttonWidth = Math.min(98, this.width - 8);
			buttonX = this.width - buttonWidth - 4;
		}

		this.addRenderableWidget(Button.builder(Component.literal("Edit"), button -> Editor.INSTANCE.open())
			.bounds(buttonX, firstButtonY, buttonWidth, 20)
			.build());

		Button recordingButton = Button.builder(
			Component.literal(Recorder.INSTANCE.getRecording() ? "Stop" : "Record"),
			button -> {
				Recorder.INSTANCE.toggle();
				button.setMessage(Component.literal(Recorder.INSTANCE.getRecording() ? "Stop" : "Record"));
			}
		).bounds(buttonX, firstButtonY + 24, buttonWidth, 20).build();
		recordingButton.active = Recorder.INSTANCE.getWriting();
		this.addRenderableWidget(recordingButton);
	}
}
