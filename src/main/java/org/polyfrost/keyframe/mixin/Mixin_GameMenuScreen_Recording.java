package org.polyfrost.keyframe.mixin;

import net.minecraft.client.gui.screens.PauseScreen;
import org.spongepowered.asm.mixin.Mixin;

/** Keyframe intentionally adds no recording controls to the vanilla pause menu. */
@Mixin(PauseScreen.class)
abstract class Mixin_GameMenuScreen_Recording {
}
