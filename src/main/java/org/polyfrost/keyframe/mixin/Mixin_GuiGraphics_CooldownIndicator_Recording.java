package org.polyfrost.keyframe.mixin;

import com.bawnorton.mixinsquared.TargetHandler;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.world.item.ItemStack;
import org.polyfrost.keyframe.export.Export;
import org.polyfrost.keyframe.playback.Keyframe;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Cancels only CooldownIndicator's injected item-background/timer renderer
 * while Keyframe is drawing a replay preview or export frame.
 *
 * The original GuiGraphics item-decoration method is left untouched, so
 * vanilla stack counts and the live HUD continue to render normally.
 */
@Mixin(value = GuiGraphics.class, priority = 2500)
abstract class Mixin_GuiGraphics_CooldownIndicator_Recording {

    @TargetHandler(
        mixin = "com.wildpvp.cooldownindicator.mixin.DrawContextMixin",
        name = "onDrawStackOverlayHead"
    )
    @Inject(method = "@MixinSquared:Handler", at = @At("HEAD"), cancellable = true)
    private void keyframe$skipCooldownIndicatorOverlay(
        Font textRenderer,
        ItemStack stack,
        int x,
        int y,
        String count,
        CallbackInfo originalCi,
        CallbackInfo ci
    ) {
        if (keyframe$isReplayRender()) ci.cancel();
    }

    @Unique
    private boolean keyframe$isReplayRender() {
        return Keyframe.INSTANCE.getPreviewing()
            || Keyframe.INSTANCE.getExporting()
            || Export.getActive()
            || Export.isExportRenderPassActive();
    }
}
