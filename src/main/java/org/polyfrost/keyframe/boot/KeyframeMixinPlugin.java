package org.polyfrost.keyframe.boot;

import net.fabricmc.loader.api.FabricLoader;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

import java.util.List;
import java.util.Set;

public class KeyframeMixinPlugin implements IMixinConfigPlugin {

    @Override
    public void onLoad(String mixinPackage) {
    }

    @Override
    public @Nullable String getRefMapperConfig() {
        return null;
    }

    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        // These legacy integrations target other mods' Mixin classes directly.
        // Modern 1.21.4 integrations use the GuiGraphics + MixinSquared handlers below.
        // Applying the legacy classes causes InvalidMixinException during client startup.
        if (mixinClassName.endsWith("Mixin_CooldownIndicator_Recording")
            || mixinClassName.endsWith("Mixin_GrappleUsesTooltip_Recording")) {
            return false;
        }
        if (mixinClassName.endsWith("_OverflowAnimations")) {
            return loaded("overflowanimations") && loaded("mixinsquared");
        }
        if (mixinClassName.endsWith("Mixin_GuiGraphics_CooldownIndicator_Recording")) {
            return loaded("mixinsquared") && hasCooldownIndicatorMixin();
        }
        return true;
    }

    private static boolean loaded(String mod) {
        return FabricLoader.getInstance().isModLoaded(mod);
    }

    private static boolean hasCooldownIndicatorMixin() {
        return KeyframeMixinPlugin.class.getClassLoader().getResource(
            "com/wildpvp/cooldownindicator/mixin/DrawContextMixin.class"
        ) != null;
    }

    @Override
    public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {
    }

    @Override
    public @Nullable List<String> getMixins() {
        return null;
    }

    @Override
    public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
    }

    @Override
    public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
    }

}
