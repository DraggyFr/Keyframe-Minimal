package org.polyfrost.keyframe.mixin;

//? if >=1.21.4 <1.21.11 {
import java.util.concurrent.CompletableFuture;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Exposes Minecraft's current reload future so startup waits for real resource completion. */
@Mixin(Minecraft.class)
public interface Mixin_Minecraft_ResourceReload {
	@Accessor("pendingReload")
	CompletableFuture<Void> getKeyframePendingReload();
}
//?}
