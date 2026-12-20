package com.circulation.circulation_networks.client.render;

import com.circulation.circulation_networks.pocket.PocketNodeClientHost;
import com.github.bsideup.jabel.Desugar;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.BufferBuilder;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.renderer.OpenGlHelper;
import net.minecraft.client.renderer.Tessellator;
import net.minecraft.client.renderer.block.model.IBakedModel;
import net.minecraft.client.renderer.block.model.ItemCameraTransforms;
import net.minecraft.client.renderer.texture.TextureMap;
import net.minecraft.client.renderer.vertex.DefaultVertexFormats;
import net.minecraft.item.ItemStack;
import net.minecraft.util.EnumFacing;
import net.minecraftforge.client.ForgeHooksClient;
import org.lwjgl.opengl.GL11;

import java.util.IdentityHashMap;

import static com.circulation.circulation_networks.client.render.PocketNodeTransform.FACE_OFFSET;

/** Attached pocket nodes reuse the FastTESR mesh, instance stream and CPU fallback. */
public final class PocketNodeBatch implements AutoCloseable {
    private static final IdentityHashMap<IBakedModel, Geometry> MODELS = new IdentityHashMap<>();
    private static final Tessellator BATCH = new Tessellator(16384);
    private static final BufferBuilder BAKE = new BufferBuilder(4096);

    private LegacyWorldRenderStateGuard guard;
    private boolean begun;

    @Desugar
    private record Geometry(NodeInstanceBatch.Mesh mesh, int[] scratch) {}

    static void clear() {
        MODELS.clear();
    }

    public void add(PocketNodeClientHost host, double x, double y, double z) {
        Minecraft mc = Minecraft.getMinecraft();
        if (guard == null) {
            guard = LegacyWorldRenderStateGuard.openHubPass("pocket nodes");
            mc.entityRenderer.enableLightmap();
            guard.establishHubLightmapProfile();
            mc.getTextureManager().bindTexture(TextureMap.LOCATION_BLOCKS_TEXTURE);
            OpenGlHelper.setLightmapTextureCoords(OpenGlHelper.lightmapTexUnit, 240, 240);
            BATCH.getBuffer().begin(GL11.GL_QUADS, DefaultVertexFormats.BLOCK);
            begun = true;
            NodeInstanceBatch.begin(BATCH.getBuffer());
        }
        EnumFacing face = host.getRecord().attachmentFace();
        if (face == null) face = EnumFacing.UP;
        x += face.getXOffset() * FACE_OFFSET;
        y += face.getYOffset() * FACE_OFFSET;
        z += face.getZOffset() * FACE_OFFSET;
        var rotation = PocketNodeTransform.of(face);
        var stack = host.getRenderStack();
        var model = PocketNodeItemStackRenderer.toBrightItemModel(PocketNodeModelCache.get(stack));
        Geometry geometry = MODELS.get(model);
        boolean hasEffect = stack.hasEffect();
        if (geometry == null && !hasEffect) {
            geometry = bake(model, stack);
            MODELS.put(model, geometry);
        }
        if (geometry == null || geometry.mesh == null || hasEffect) {
            drawItem(stack, model, x, y, z, rotation);
            return;
        }
        var target = BATCH.getBuffer();
        if (!NodeInstanceBatch.submit(target, geometry.mesh, x, y, z, rotation.angle, 0, 0, 0, rotation.ax, rotation.ay, rotation.az)) {
            NodeVertexTransform.copy(geometry.mesh.vertices, geometry.scratch, x, y, z, rotation.angle,
                0, 0, 0, rotation.ax, rotation.ay, rotation.az);
            target.addVertexData(geometry.scratch);
        }
    }

    private static Geometry bake(IBakedModel model, ItemStack stack) {
        var perspective = model.handlePerspective(ItemCameraTransforms.TransformType.GUI);
        var transformed = perspective.getLeft();
        var format = DefaultVertexFormats.ITEM;
        if (transformed.isBuiltInRenderer() || !RotatingModelRenderHelper.supportsFastBatch()
            || format.getIntegerSize() != 7 || format.getColorOffset() != 12 || format.getUvOffsetById(0) != 16) {
            return new Geometry(null, null);
        }
        var renderer = Minecraft.getMinecraft().getRenderItem();
        BAKE.begin(GL11.GL_QUADS, format);
        try {
            for (EnumFacing face : EnumFacing.VALUES) {
                renderer.renderQuads(BAKE, transformed.getQuads(null, face, 0L), -1, stack);
            }
            renderer.renderQuads(BAKE, transformed.getQuads(null, null, 0L), -1, stack);
        } finally {
            BAKE.finishDrawing();
        }
        int[] vertices = new int[BAKE.getVertexCount() * 7];
        BAKE.getByteBuffer().asIntBuffer().get(vertices);
        PocketNodeTransform.bake(vertices, perspective.getRight(), model.isGui3d());
        return new Geometry(NodeInstanceBatch.retain(vertices), new int[vertices.length]);
    }

    private static void drawItem(ItemStack stack, IBakedModel model, double x, double y, double z, PocketNodeTransform rotation) {
        GlStateManager.pushMatrix();
        try {
            GlStateManager.translate(x, y, z);
            GlStateManager.rotate(rotation.angle, rotation.ax, rotation.ay, rotation.az);
            GlStateManager.scale(0.5F, 0.5F, model.isGui3d() ? 0.001F : 0.5F);
            model = ForgeHooksClient.handleCameraTransforms(model, ItemCameraTransforms.TransformType.GUI, false);
            Minecraft.getMinecraft().getRenderItem().renderItem(stack, model);
        } finally {
            GlStateManager.popMatrix();
        }
    }

    @Override
    public void close() {
        if (guard == null) return;
        try (var ignored = guard) {
            if (!begun) return;
            try {
                Minecraft.getMinecraft().getTextureManager().bindTexture(TextureMap.LOCATION_BLOCKS_TEXTURE);
                NodeInstanceBatch.flush();
            } finally {
                BATCH.draw();
            }
        }
    }
}
