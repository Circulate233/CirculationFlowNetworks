package com.circulation.circulation_networks.client.render;

import com.circulation.circulation_networks.CirculationFlowNetworks;
import com.circulation.circulation_networks.gui.component.base.AtlasRegion;
import com.circulation.circulation_networks.gui.component.base.ComponentAtlas;
import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexBuffer;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.client.event.RegisterShadersEvent;
import net.minecraftforge.fml.ModList;
import org.joml.Matrix4f;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL;

import java.io.IOException;
import java.util.EnumMap;

/** World overlays reuse the node instance stream and the game's position-only vertex buffers. */
public final class OverlayRenderer {
    private static final EnumMap<OverlayBatch.Shape, VertexBuffer> MESHES = new EnumMap<>(OverlayBatch.Shape.class);
    private static ShaderInstance colored, textured;
    private static float outlineWidth;

    private OverlayRenderer() {}

    static void registerShaders(RegisterShadersEvent event) {
        colored = textured = null;
        float[] range = new float[2];
        GL11.glGetFloatv(GL12.GL_ALIASED_LINE_WIDTH_RANGE, range);
        boolean forwardCompatible = (GL11.glGetInteger(GL30.GL_CONTEXT_FLAGS) & GL30.GL_CONTEXT_FLAG_FORWARD_COMPATIBLE_BIT) != 0;
        outlineWidth = forwardCompatible ? 1.0F : Math.min(2.0F, range[1]);
        if (!Lwjgl3NodeInstanceStream.supportsInstancing()
            || !(GL.getCapabilities().OpenGL33 || GL.getCapabilities().GL_ARB_explicit_attrib_location)
            || ModList.get().isLoaded("iris") || ModList.get().isLoaded("oculus")) return;
        register(event, "overlay_instances", false);
        register(event, "warning_instances", true);
    }

    private static void register(RegisterShadersEvent event, String name, boolean icon) {
        var resources = event.getResourceProvider();
        String vanilla = icon ? "position_tex" : "position_color";
        var vertex = resources.getResource(new ResourceLocation("minecraft", "shaders/core/" + vanilla + ".vsh"));
        if (vertex.isEmpty() || !vertex.get().sourcePackId().equals("vanilla")) return;
        try {
            event.registerShader(new ShaderInstance(resources,
                new ResourceLocation(CirculationFlowNetworks.MOD_ID, name), DefaultVertexFormat.POSITION),
                shader -> {
                    if (shader.MODEL_VIEW_MATRIX == null || shader.PROJECTION_MATRIX == null || shader.COLOR_MODULATOR == null
                        || GL20.glGetAttribLocation(shader.getId(), "InstanceMatrix") != ModernNodeInstances.MATRIX_ATTRIBUTE) return;
                    if (!icon) colored = shader;
                    else if (shader.getUniform("UvRect") != null) textured = shader;
                });
        } catch (IOException | RuntimeException failure) {
            CirculationFlowNetworks.LOGGER.warn("Using batched vanilla vertices for {}", name, failure);
        }
    }

    static void clear() {
        for (VertexBuffer mesh : MESHES.values()) mesh.close();
        MESHES.clear();
    }

    public static void drawIcons(Matrix4f view, OverlayBatch icons, AtlasRegion region) {
        draw(view, icons, null, region, false);
    }

    public static void drawOverlay(Matrix4f view, OverlayBatch first, OverlayBatch second) {
        draw(view, first, second, null, false);
    }

    public static void drawRanges(Matrix4f view, OverlayBatch ranges) {
        draw(view, ranges, null, null, true);
    }

    private static void draw(Matrix4f view, OverlayBatch first, OverlayBatch second, AtlasRegion region, boolean depth) {
        if (first.isEmpty() && (second == null || second.isEmpty())) return;
        var previous = RenderSystem.getShader();
        int texture = RenderSystem.getShaderTexture(0);
        float[] color = RenderSystem.getShaderColor();
        float r = color[0], g = color[1], b = color[2], a = color[3];
        boolean cull = GL11.glIsEnabled(GL11.GL_CULL_FACE);
        boolean blend = GL11.glIsEnabled(GL11.GL_BLEND);
        int srcRgb = GL11.glGetInteger(GL14.GL_BLEND_SRC_RGB);
        int dstRgb = GL11.glGetInteger(GL14.GL_BLEND_DST_RGB);
        int srcAlpha = GL11.glGetInteger(GL14.GL_BLEND_SRC_ALPHA);
        int dstAlpha = GL11.glGetInteger(GL14.GL_BLEND_DST_ALPHA);
        boolean outline = second != null && second.shape == OverlayBatch.Shape.OUTLINE;
        float lineWidth = outline ? GL11.glGetFloat(GL11.GL_LINE_WIDTH) : 0;
        boolean depthTest = GL11.glIsEnabled(GL11.GL_DEPTH_TEST);
        boolean depthMask = GL11.glGetBoolean(GL11.GL_DEPTH_WRITEMASK);
        try {
            if (outline && outlineWidth > 0) GL11.glLineWidth(outlineWidth);
            RenderSystem.enableBlend();
            RenderSystem.disableCull();
            if (depth) RenderSystem.enableDepthTest();
            else RenderSystem.disableDepthTest();
            RenderSystem.depthMask(false);
            RenderSystem.setShaderColor(1, 1, 1, 1);
            if (region != null) ComponentAtlas.INSTANCE.bind();
            ShaderInstance shader = region == null ? colored : textured;
            if (shader == null) {
                drawVanilla(view, first, second, region);
            } else {
                drawInstanced(view, first, second, region, shader);
            }
        } finally {
            if (region != null) RenderSystem.setShaderTexture(0, texture);
            RenderSystem.setShader(() -> previous);
            RenderSystem.setShaderColor(r, g, b, a);
            RenderSystem.depthMask(depthMask);
            if (depthTest) RenderSystem.enableDepthTest();
            else RenderSystem.disableDepthTest();
            if (cull) RenderSystem.enableCull();
            if (outline) GL11.glLineWidth(lineWidth);
            RenderSystem.blendFuncSeparate(srcRgb, dstRgb, srcAlpha, dstAlpha);
            if (blend) RenderSystem.enableBlend();
            else RenderSystem.disableBlend();
        }
    }

    private static void setBlend(boolean additive) {
        if (additive) RenderSystem.blendFuncSeparate(GL11.GL_SRC_ALPHA, GL11.GL_ONE, GL11.GL_SRC_ALPHA, GL11.GL_ONE);
        else RenderSystem.defaultBlendFunc();
    }

    private static void drawInstanced(Matrix4f view, OverlayBatch first, OverlayBatch second,
                                      AtlasRegion region, ShaderInstance shader) {
        int vao = GL11.glGetInteger(GL30.GL_VERTEX_ARRAY_BINDING);
        int buffer = GL11.glGetInteger(GL15.GL_ARRAY_BUFFER_BINDING);
        try {
            shader.MODEL_VIEW_MATRIX.set(view);
            shader.PROJECTION_MATRIX.set(RenderSystem.getProjectionMatrix());
            shader.COLOR_MODULATOR.set(1.0F, 1.0F, 1.0F, 1.0F);
            if (region != null) {
                shader.setSampler("Sampler0", RenderSystem.getShaderTexture(0));
                shader.getUniform("UvRect").set(region.u0(), region.v0(), region.u1(), region.v1());
            }
            shader.apply();
            setBlend(second != null);
            drawInstances(first);
            if (second != null) drawInstances(second);
        } finally {
            shader.clear();
            VertexBuffer.unbind();
            GlStateManager._glBindVertexArray(vao);
            GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, buffer);
        }
    }

    private static VertexFormat.Mode mode(OverlayBatch.Shape shape) {
        return shape == OverlayBatch.Shape.OUTLINE ? VertexFormat.Mode.DEBUG_LINES : VertexFormat.Mode.QUADS;
    }

    private static void drawInstances(OverlayBatch batch) {
        if (batch.isEmpty()) return;
        VertexBuffer mesh = MESHES.computeIfAbsent(batch.shape, OverlayRenderer::upload);
        ModernNodeInstances.drawOverlay(mesh, mode(batch.shape), batch);
    }

    private static VertexBuffer upload(OverlayBatch.Shape shape) {
        BufferBuilder buffer = Tesselator.getInstance().getBuilder();
        buffer.begin(mode(shape), DefaultVertexFormat.POSITION);
        float[] v = shape.vertices;
        for (int i = 0; i < v.length; i += 3) buffer.vertex(v[i], v[i + 1], v[i + 2]).endVertex();
        return RotatingModelVBORenderer.uploadNew(buffer.end());
    }

    private static void drawVanilla(Matrix4f view, OverlayBatch first, OverlayBatch second, AtlasRegion region) {
        var stack = RenderSystem.getModelViewStack();
        stack.pushPose();
        try {
            stack.last().pose().set(view);
            RenderSystem.applyModelViewMatrix();
            if (second == null) {
                setBlend(false);
                if (region == null) RenderSystem.setShader(GameRenderer::getPositionColorShader);
                else RenderSystem.setShader(GameRenderer::getPositionTexShader);
                emit(first, region, false);
                return;
            }
            // In 1.20.1 position_color.json applies its own blend mode. Override it after apply().
            RenderSystem.setShader(GameRenderer::getPositionColorShader);
            ShaderInstance shader = RenderSystem.getShader();
            try {
                if (shader.MODEL_VIEW_MATRIX != null) shader.MODEL_VIEW_MATRIX.set(view);
                if (shader.PROJECTION_MATRIX != null) shader.PROJECTION_MATRIX.set(RenderSystem.getProjectionMatrix());
                if (shader.COLOR_MODULATOR != null) shader.COLOR_MODULATOR.set(RenderSystem.getShaderColor());
                shader.apply();
                setBlend(true);
                emit(first, null, true);
                emit(second, null, true);
            } finally {
                shader.clear();
            }
        } finally {
            stack.popPose();
            RenderSystem.applyModelViewMatrix();
        }
    }

    private static void emit(OverlayBatch batch, AtlasRegion region, boolean shaderApplied) {
        if (batch.isEmpty()) return;
        var format = region == null ? DefaultVertexFormat.POSITION_COLOR : DefaultVertexFormat.POSITION_TEX;
        BufferBuilder buffer = Tesselator.getInstance().getBuilder();
        buffer.begin(mode(batch.shape), format);
        batch.emit((index, x, y, z, r, g, b, a) -> {
            if (region == null) {
                buffer.vertex(x, y, z).color(r, g, b, a).endVertex();
            } else {
                buffer.vertex(x, y, z).uv(index == 0 || index == 3 ? region.u0() : region.u1(),
                    index < 2 ? region.v1() : region.v0()).endVertex();
            }
        });
        if (shaderApplied) BufferUploader.draw(buffer.end());
        else BufferUploader.drawWithShader(buffer.end());
    }
}
