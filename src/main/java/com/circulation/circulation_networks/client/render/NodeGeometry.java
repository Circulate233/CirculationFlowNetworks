package com.circulation.circulation_networks.client.render;

import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.QuadInstance;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.Direction;
import net.minecraft.util.RandomSource;

import java.util.ArrayList;
import java.util.List;

final class NodeGeometry {
    // Used only while emitting vertices on the render thread. Deferred submissions capture their light value.
    private static final QuadInstance QUAD = new QuadInstance();

    final List<BakedQuad> cutout = new ArrayList<>();
    final List<BakedQuad> translucent = new ArrayList<>();
    private GpuBuffer vertices;

    @SuppressWarnings("deprecation")
    NodeGeometry(BlockStateModel model) {
        var parts = new ObjectArrayList<BlockStateModelPart>();
        model.collectParts(RandomSource.create(42L), parts);
        for (var part : parts) {
            split(part.getQuads(null));
            for (Direction face : Direction.values()) {
                split(part.getQuads(face));
            }
        }
    }

    private void split(List<BakedQuad> quads) {
        for (var quad : quads) {
            (quad.materialInfo().layer().translucent() ? translucent : cutout).add(quad);
        }
    }

    static void emit(List<BakedQuad> quads, PoseStack.Pose pose, VertexConsumer buffer, int light) {
        QUAD.setColor(-1);
        QUAD.setLightCoords(light);
        for (var quad : quads) {
            buffer.putBakedQuad(pose, quad, QUAD);
        }
    }

    GpuBuffer vertices() {
        if (vertices == null) {
            try (var arena = new ByteBufferBuilder(4096)) {
                var builder = new BufferBuilder(arena, PrimitiveTopology.QUADS, DefaultVertexFormat.ENTITY);
                emit(cutout, new PoseStack().last(), builder, 0);
                try (MeshData mesh = builder.buildOrThrow()) {
                    vertices = RenderSystem.getDevice().createBuffer(() -> "CFN node mesh", GpuBuffer.USAGE_VERTEX, mesh.vertexBuffer());
                }
            }
        }
        return vertices;
    }

    void close() {
        if (vertices != null) {
            vertices.close();
            vertices = null;
        }
    }
}
