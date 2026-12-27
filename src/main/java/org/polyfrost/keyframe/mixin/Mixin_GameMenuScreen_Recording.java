package org.polyfrost.keyframe.mixin;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.narration.NarratableEntry;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.gui.components.Renderable;
import net.minecraft.network.chat.Component;
import org.polyfrost.keyframe.editor.EditorScreenKt;
import org.polyfrost.keyframe.playback.Keyframe;
import org.polyfrost.keyframe.recording.Recorder;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(PauseScreen.class)
abstract class Mixin_GameMenuScreen_Recording {
	@Shadow protected int width;
	@Shadow protected int height;
	@Shadow protected abstract <T extends GuiEventListener & Renderable & NarratableEntry> T addRenderableWidget(T widget);

	@Inject(method = "init", at = @At("TAIL"))
	private void keyframe$addRecordButton(CallbackInfo ci) {
		if (!Recorder.INSTANCE.getWriting() && !Keyframe.INSTANCE.getActive()) return;
		int x = Math.clamp(this.width / 2 + 104, 4, Math.max(4, this.width - 24));
		int y = Math.clamp(this.height / 4 + 32, 4, Math.max(4, this.height - 24));
		String label = Recorder.INSTANCE.getRecording() || Keyframe.INSTANCE.getActive() ? "■" : "●";
		this.addRenderableWidget(Button.builder(Component.literal(label), button -> {
			Minecraft.getInstance().setScreen(null);
			if (Recorder.INSTANCE.getRecording()) EditorScreenKt.stopRecordingAndName();
			else Recorder.INSTANCE.toggle();
		}).bounds(x, y, 20, 20).build());
	}
}
