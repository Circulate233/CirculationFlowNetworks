package com.circulation.circulation_networks.mixins.mc;

import com.circulation.circulation_networks.client.render.NodeInstanceBatch;
import net.minecraft.client.renderer.Tessellator;
import net.minecraft.client.renderer.tileentity.TileEntityRendererDispatcher;
import net.minecraftforge.client.MinecraftForgeClient;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(TileEntityRendererDispatcher.class)
public abstract class MixinNodeRenderBatch {
    @Shadow(remap = false) private Tessellator batchBuffer;

    @Inject(method = "preDrawBatch", at = @At("RETURN"), remap = false)
    private void beginNodeBatch(CallbackInfo ci) {
        NodeInstanceBatch.begin(MinecraftForgeClient.getRenderPass() == 0 ? batchBuffer.getBuffer() : null);
    }

    @Inject(method = "drawBatch", remap = false, at = @At(value = "INVOKE", remap = true,
        target = "Lnet/minecraft/client/renderer/Tessellator;draw()V"))
    private void drawNodeInstances(int pass, CallbackInfo ci) {
        NodeInstanceBatch.flush();
    }
}
