package com.circulation.circulation_networks.client.render;

import com.circulation.circulation_networks.pocket.PocketNodeClientHost;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.math.Axis;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.core.Direction;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.item.ItemDisplayContext;
import org.joml.Vector3f;

import java.util.IdentityHashMap;

/** Keep translucent pocket quads in the regular sorted layer, with one transform per model and face. */
public final class PocketNodeBatch implements AutoCloseable {
    private static final double FACE_OFFSET = 0.503D;
    private static final IdentityHashMap<BakedModel, PocketNodeVertices[]> MODELS = new IdentityHashMap<>();
    private static long nextFrame;

    private final MultiBufferSource.BufferSource buffers;
    private final RenderType layer = RenderType.entityTranslucent(InventoryMenu.BLOCK_ATLAS);
    private final PoseStack.Pose view;
    private final Vector3f origin = new Vector3f();
    private final long frame = ++nextFrame;
    private VertexConsumer out;

    public PocketNodeBatch(PoseStack stack, MultiBufferSource.BufferSource buffers) {
        this.view = stack.last();
        this.buffers = buffers;
    }

    public void add(PocketNodeClientHost host, double x, double y, double z) {
        Direction face = host.getRecord().getAttachmentFace();
        if (face == null) face = Direction.UP;
        var model = PocketNodeItemStackRenderer.toBrightItemModel(PocketNodeModelCache.get(host.getRenderStack()));
        var slots = MODELS.computeIfAbsent(model, ignored -> new PocketNodeVertices[Direction.values().length]);
        var vertices = slots[face.ordinal()];
        if (vertices == null) {
            vertices = bake(model, face);
            slots[face.ordinal()] = vertices;
        }

        view.pose().transformPosition((float) (x + face.getStepX() * FACE_OFFSET), (float) (y + face.getStepY() * FACE_OFFSET),
            (float) (z + face.getStepZ() * FACE_OFFSET), origin);
        if (out == null) out = buffers.getBuffer(layer);
        vertices.prepare(frame, view);
        vertices.emit(out, origin.x, origin.y, origin.z);
    }

    private static PocketNodeVertices bake(BakedModel model, Direction face) {
        PoseStack stack = new PoseStack();
        switch (face) {
            case DOWN -> {
                stack.mulPose(Axis.XP.rotationDegrees(90));
                stack.mulPose(Axis.ZP.rotationDegrees(180));
            }
            case UP -> stack.mulPose(Axis.XP.rotationDegrees(-90));
            case NORTH -> stack.mulPose(Axis.YP.rotationDegrees(180));
            case WEST -> stack.mulPose(Axis.YP.rotationDegrees(-90));
            case EAST -> stack.mulPose(Axis.YP.rotationDegrees(90));
            case SOUTH -> {}
        }
        stack.scale(0.5F, 0.5F, model.isGui3d() ? 0.001F : 0.5F);
        model.getTransforms().getTransform(ItemDisplayContext.GUI).apply(false, stack);
        stack.translate(-0.5F, -0.5F, -0.5F);
        var vertices = new PocketNodeVertices();
        Minecraft.getInstance().getBlockRenderer().getModelRenderer().renderModel(stack.last(), vertices, null, model,
            1, 1, 1, LightTexture.FULL_BRIGHT, OverlayTexture.NO_OVERLAY);
        return vertices;
    }

    @Override
    public void close() {
        if (out != null) buffers.endBatch(layer);
    }

    static void clear() {
        MODELS.clear();
    }
}
