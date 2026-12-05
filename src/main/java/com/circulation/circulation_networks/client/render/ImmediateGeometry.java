package com.circulation.circulation_networks.client.render;

import com.mojang.blaze3d.PrimitiveTopology;
import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.client.renderer.rendertype.RenderType;

/** Render-thread scratch space for immediate HUD and overlay geometry. */
public final class ImmediateGeometry {
    private static final ByteBufferBuilder ARENA = new ByteBufferBuilder(64 * 1024);

    private ImmediateGeometry() {}

    public static BufferBuilder begin(PrimitiveTopology topology, VertexFormat format) {
        return new BufferBuilder(ARENA, topology, format);
    }

    public static void draw(RenderType type, MeshData mesh) {
        try (mesh) {
            var state = mesh.drawState();
            var memory = RenderSystem.getDevice().createCommandEncoder().transientMemory();
            int stride = state.format().getVertexSize();
            var vertices = memory.uploadGpu(mesh.vertexBuffer(), stride, GpuBuffer.USAGE_VERTEX);
            var sequence = RenderSystem.getSequentialBuffer(state.primitiveTopology());
            var indices = sequence.getBuffer(state.indexCount());
            type.prepare().drawFromBuffer(vertices.buffer(), indices, sequence.type(),
                Math.toIntExact(vertices.offset() / stride), 0, state.indexCount());
        }
    }
}
