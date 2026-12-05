package com.circulation.circulation_networks.mixins.mc;

import com.circulation.circulation_networks.client.render.NodeInstanceBatch;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(LevelRenderer.class)
abstract class MixinLevelRenderer {
    @Inject(method = "submitFeatures", at = @At("HEAD"))
    private void circulationNetworks$beginNodeBatch(LevelRenderState level, SubmitNodeCollector collector,
                                                   boolean outlines, CallbackInfo ci) {
        NodeInstanceBatch.begin(collector);
    }

    @Inject(method = "submitFeatures", at = @At("RETURN"))
    private void circulationNetworks$prepareNodeBatch(LevelRenderState level, SubmitNodeCollector collector,
                                                     boolean outlines, CallbackInfo ci) {
        NodeInstanceBatch.prepare();
    }
}
