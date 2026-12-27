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
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Comparator;
import java.util.List;

@Mixin(PauseScreen.class)
abstract class Mixin_GameMenuScreen_Recording {
	@Shadow protected int width;
	@Shadow protected int height;
	@Shadow protected abstract <T extends GuiEventListener & Renderable & NarratableEntry> T addRenderableWidget(T widget);

	@Inject(method = "init", at = @At("TAIL"))
	private void keyframe$addRecordButton(CallbackInfo ci) {
		if (!Recorder.INSTANCE.getWriting() && !Keyframe.INSTANCE.getActive()) return;

		int[] position = keyframe$buttonPosition();
		String label = Recorder.INSTANCE.getRecording() || Keyframe.INSTANCE.getActive() ? "■" : "●";
		this.addRenderableWidget(Button.builder(Component.literal(label), button -> {
			Minecraft.getInstance().setScreen(null);
			if (Recorder.INSTANCE.getRecording()) EditorScreenKt.stopRecordingAndName();
			else Recorder.INSTANCE.toggle();
		}).bounds(position[0], position[1], 20, 20).build());
	}

	@Unique
	private int[] keyframe$buttonPosition() {
		final int buttonSize = 20;
		final int gap = 4;
		final int margin = 4;
		final int maxX = Math.max(margin, this.width - buttonSize - margin);
		List<Button> existing = ((PauseScreen) (Object) this).children().stream()
			.filter(Button.class::isInstance)
			.map(Button.class::cast)
			.toList();

		// The wide, horizontally centered control is the vanilla "Back to Game" button.
		Button backToGame = existing.stream()
			.filter(button -> button.getWidth() >= 160)
			.filter(button -> Math.abs(button.getX() * 2 + button.getWidth() - this.width) <= 16)
			.min(Comparator.comparingInt(Button::getY))
			.orElse(null);

		int rowY = backToGame != null ? backToGame.getY() : Math.clamp(this.height / 4 + 32, margin, Math.max(margin, this.height - buttonSize - margin));
		int wantedX = backToGame != null ? backToGame.getX() + backToGame.getWidth() + gap : this.width / 2 + 104;

		// Prefer the empty space immediately to the right of "Back to Game".
		if (wantedX <= maxX && !keyframe$overlaps(existing, wantedX, rowY)) {
			return new int[] { wantedX, rowY };
		}

		// If that space is occupied or outside the viewport, stack below the
		// right-side control(s) on the same row rather than covering them.
		final int targetHalf = backToGame != null
			? backToGame.getX() + backToGame.getWidth() / 2
			: this.width / 2;
		Button rightSide = existing.stream()
			.filter(button -> Math.abs(button.getY() - rowY) <= 3)
			.filter(button -> button.getX() >= targetHalf)
			.min(Comparator.comparingInt(Button::getX))
			.orElse(null);

		int x = rightSide != null
			? Math.clamp(rightSide.getX(), margin, maxX)
			: Math.clamp(backToGame != null ? backToGame.getX() + backToGame.getWidth() - buttonSize : wantedX, margin, maxX);
		int y = existing.stream()
			.filter(button -> Math.abs(button.getY() - rowY) <= 3)
			.mapToInt(button -> button.getY() + button.getHeight())
			.max()
			.orElse(rowY + buttonSize) + gap;

		for (int attempt = 0; attempt <= existing.size() && y + buttonSize <= this.height - margin; attempt++) {
			final int candidateY = y;
			int occupiedBottom = existing.stream()
				.filter(button -> keyframe$overlaps(button, x, candidateY))
				.mapToInt(button -> button.getY() + button.getHeight())
				.max()
				.orElse(-1);
			if (occupiedBottom < 0) return new int[] { x, y };
			y = occupiedBottom + gap;
		}

		// Very short pause-menu layouts: use the left edge of the main button
		// only when that spot is free, otherwise clamp the stacked position.
		int leftX = backToGame != null
			? Math.clamp(backToGame.getX() - buttonSize - gap, margin, maxX)
			: Math.clamp(this.width / 2 - 124, margin, maxX);
		if (!keyframe$overlaps(existing, leftX, rowY)) return new int[] { leftX, rowY };

		y = Math.clamp(y, margin, Math.max(margin, this.height - buttonSize - margin));
		return new int[] { x, y };
	}

	@Unique
	private boolean keyframe$overlaps(List<Button> buttons, int x, int y) {
		return buttons.stream().anyMatch(button -> keyframe$overlaps(button, x, y));
	}

	@Unique
	private boolean keyframe$overlaps(Button button, int x, int y) {
		return x < button.getX() + button.getWidth()
			&& x + 20 > button.getX()
			&& y < button.getY() + button.getHeight()
			&& y + 20 > button.getY();
	}
}
