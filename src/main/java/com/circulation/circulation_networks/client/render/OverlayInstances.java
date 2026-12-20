package com.circulation.circulation_networks.client.render;

import com.circulation.circulation_networks.CirculationFlowNetworks;
import com.circulation.circulation_networks.gui.component.base.AtlasRegion;
import com.circulation.circulation_networks.utils.RenderingUtils;
import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.shaders.UniformType;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.logging.LogUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.DynamicUniformStorage;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.resources.Identifier;
import net.neoforged.fml.ModList;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.EnumMap;
import java.util.OptionalDouble;
import java.util.OptionalInt;

/** Retain the unit geometry across frames and stream only 64 bytes per instance. */
final class OverlayInstances {
    static final int PAGE_SIZE = 128;
    private static final EnumMap<OverlayBatch.Shape, Mesh> MESHES = new EnumMap<>(OverlayBatch.Shape.class);
    private static DynamicUniformStorage<Page> uniforms;
    private static boolean used;

    private OverlayInstances() {}

    static boolean draw(OverlayBatch batch, RenderType type, AtlasRegion region) {
        if (RenderSystem.outputColorTextureOverride != null || RenderSystem.outputDepthTextureOverride != null
                || RenderSystem.getScissorStateForRenderTypeDraws().enabled()) return false;
        Layer layer = switch (batch.shape) {
            case ICON -> Layer.ICON;
            case OUTLINE -> Layer.OUTLINE;
            default -> type == RenderingUtils.OVERLAY_DEBUG_QUADS ? Layer.OVERLAY : Layer.RANGE;
        };
        if (layer.disabled) return false;
        Mesh mesh;
        try {
            if (layer.pipeline == null && !layer.initialize(type)) {
                layer.disabled = true;
                return false;
            }
            if (uniforms == null) {
                uniforms = new DynamicUniformStorage<>("CFN overlay instances", PAGE_SIZE * OverlayBatch.STRIDE * Float.BYTES, 8);
            }
            mesh = MESHES.get(batch.shape);
            if (mesh == null || mesh.region != region) {
                var replacement = upload(batch.shape, type, region);
                if (mesh != null) mesh.vertices.close();
                MESHES.put(batch.shape, replacement);
                mesh = replacement;
            }
        } catch (RuntimeException failure) {
            LogUtils.getLogger().warn("Using vanilla overlay batches for {}", layer, failure);
            layer.disabled = true;
            return false;
        }

        // Finish all setup before submitting the first page. Never replay a partially drawn batch.
        Page[] pages = pages(batch);
        used = true;
        var slices = uniforms.writeUniforms(pages);
        var sequence = RenderSystem.getSequentialBuffer(type.mode());
        var indices = sequence.getBuffer(mesh.indices);
        var stack = RenderSystem.getModelViewStack();
        stack.pushMatrix();
        GpuBufferSlice transforms;
        try {
            if (layer == Layer.OVERLAY) RenderSystem.getProjectionType().applyLayeringTransform(stack, 1.0F);
            transforms = RenderSystem.getDynamicUniforms().writeTransform(RenderSystem.getModelViewMatrix(),
                new Vector4f(1), new Vector3f(), new Matrix4f());
        } finally {
            stack.popMatrix();
        }
        var textures = type.state.getTextures();
        var target = type.outputTarget().getRenderTarget();
        try (var pass = RenderSystem.getDevice().createCommandEncoder().createRenderPass(() -> "CFN overlay instances",
                target.getColorTextureView(), OptionalInt.empty(), target.getDepthTextureView(), OptionalDouble.empty())) {
            pass.setPipeline(layer.pipeline);
            RenderSystem.bindDefaultUniforms(pass);
            pass.setUniform("DynamicTransforms", transforms);
            textures.forEach((name, texture) -> pass.bindTexture(name, texture.textureView(), texture.sampler()));
            pass.setIndexBuffer(indices, sequence.type());
            pass.setVertexBuffer(0, mesh.vertices);
            for (int i = 0; i < pages.length; i++) {
                pass.setUniform("OverlayInstances", slices[i]);
                pass.drawIndexed(0, 0, mesh.indices, pages[i].count);
            }
        }
        return true;
    }

    private static Mesh upload(OverlayBatch.Shape shape, RenderType type, AtlasRegion region) {
        try (var arena = new ByteBufferBuilder(4096)) {
            var buffer = new BufferBuilder(arena, type.mode(), type.format());
            float[] vertices = shape.vertices;
            for (int i = 0; i < vertices.length; i += 3) {
                OverlayRenderer.vertex(buffer, shape, region, i / 3, vertices[i], vertices[i + 1], vertices[i + 2], 1, 1, 1, 1);
            }
            try (var data = buffer.buildOrThrow()) {
                return new Mesh(RenderSystem.getDevice().createBuffer(() -> "CFN overlay " + shape,
                    GpuBuffer.USAGE_VERTEX, data.vertexBuffer()), data.drawState().indexCount(), region);
            }
        }
    }

    static void endFrame() {
        if (used) uniforms.endFrame();
        used = false;
    }

    static void clear() {
        used = false;
        for (Mesh mesh : MESHES.values()) mesh.vertices.close();
        MESHES.clear();
        for (Layer layer : Layer.values()) {
            layer.pipeline = null;
            layer.disabled = false;
        }
        if (uniforms != null) {
            uniforms.close();
            uniforms = null;
        }
    }

    private enum Layer {
        ICON("position_tex_color"), OUTLINE("rendertype_lines"), OVERLAY("position_color"), RANGE("position_color");

        final String shader;
        RenderPipeline pipeline;
        boolean disabled;

        Layer(String shader) {
            this.shader = shader;
        }

        boolean initialize(RenderType type) {
            var manager = Minecraft.getInstance().getResourceManager();
            var source = Identifier.withDefaultNamespace("shaders/core/" + shader + ".vsh");
            if (ModList.get().isLoaded("iris") || manager.getResource(source)
                .map(resource -> !resource.sourcePackId().equals("vanilla")).orElse(true)) return false;

            var builder = type.pipeline().toBuilder()
                .withLocation(Identifier.fromNamespaceAndPath(CirculationFlowNetworks.MOD_ID, "overlay_instances_" + name().toLowerCase(java.util.Locale.ROOT)))
                .withVertexShader(Identifier.fromNamespaceAndPath(CirculationFlowNetworks.MOD_ID, "core/overlay_instances"))
                .withUniform("OverlayInstances", UniformType.UNIFORM_BUFFER);
            if (this == ICON) builder.withShaderDefine("CFN_TEXTURED");
            if (this == OUTLINE) builder.withShaderDefine("CFN_OUTLINE");
            pipeline = builder.build();
            return RenderSystem.getDevice().precompilePipeline(pipeline).isValid();
        }
    }

    private record Mesh(GpuBuffer vertices, int indices, AtlasRegion region) {}

    static Page[] pages(OverlayBatch batch) {
        Page[] pages = new Page[(batch.count + PAGE_SIZE - 1) / PAGE_SIZE];
        for (int i = 0; i < pages.length; i++) {
            int base = i * PAGE_SIZE;
            pages[i] = new Page(batch, base, Math.min(PAGE_SIZE, batch.count - base));
        }
        return pages;
    }

    record Page(OverlayBatch batch, int base, int count) implements DynamicUniformStorage.DynamicUniform {
        @Override
        public void write(ByteBuffer buffer) {
            buffer.order(ByteOrder.nativeOrder()).asFloatBuffer()
                .put(batch.poses, base * OverlayBatch.STRIDE, count * OverlayBatch.STRIDE);
        }
    }
}
