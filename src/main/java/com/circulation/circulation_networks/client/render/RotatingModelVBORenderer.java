package com.circulation.circulation_networks.client.render;

import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.Sheets;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.Identifier;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.client.NeoForgeRenderTypes;
import org.joml.Quaternionf;

import java.util.HashMap;
import java.util.Map;

public final class RotatingModelVBORenderer {

    private static final Map<Identifier, NodeGeometry> GEOMETRY = new HashMap<>();

    private static final Quaternionf ROTATION = new Quaternionf();
    private static final RenderType WORLD_CUTOUT_RENDER_TYPE = Sheets.cutoutBlockSheet();
    private static final RenderType WORLD_TRANSLUCENT_RENDER_TYPE = NeoForgeRenderTypes.BLOCK_ITEM_UNSORTED_TRANSLUCENT.get();
    private static final RenderType WORLD_CUTOUT_NO_CULL_RENDER_TYPE = RenderTypes.entityCutout(Sheets.BLOCKS_MAPPER.sheet());
    private static final RenderType WORLD_TRANSLUCENT_NO_CULL_RENDER_TYPE = RenderTypes.entityTranslucent(Sheets.BLOCKS_MAPPER.sheet());
    private static final RenderType ITEM_CUTOUT_RENDER_TYPE = Sheets.cutoutBlockItemSheet();
    private static final RenderType ITEM_TRANSLUCENT_RENDER_TYPE = NeoForgeRenderTypes.BLOCK_ITEM_UNSORTED_TRANSLUCENT.get();
    private static RenderSession currentSession;

    private RotatingModelVBORenderer() {
    }

    public static RenderSession beginRenderSession(SubmitNodeCollector submitNodeCollector) {
        return beginRenderSession(submitNodeCollector, null);
    }

    static RenderSession beginRenderSession(SubmitNodeCollector submitNodeCollector, BlockEntityRenderState state) {
        currentSession = new RenderSession(currentSession, submitNodeCollector, state);
        return currentSession;
    }

    public static void renderFullBrightYAxis(PoseStack poseStack, BlockState state, Identifier modelLocation,
                                             float angle, float pivotX, float pivotY, float pivotZ) {
        renderFullBright(poseStack, state, modelLocation, angle, pivotX, pivotY, pivotZ, 0.0F, 1.0F, 0.0F);
    }

    public static void renderFullBright(PoseStack poseStack, BlockState state, Identifier modelLocation,
                                        float angle, float pivotX, float pivotY, float pivotZ,
                                        float axisX, float axisY, float axisZ) {
        renderFullBright(poseStack, state, modelLocation, angle, pivotX, pivotY, pivotZ, axisX, axisY, axisZ, false);
    }

    public static void renderFullBrightNoCullYAxis(PoseStack poseStack, BlockState state, Identifier modelLocation,
                                                   float angle, float pivotX, float pivotY, float pivotZ) {
        renderFullBrightNoCull(poseStack, state, modelLocation, angle, pivotX, pivotY, pivotZ, 0.0F, 1.0F, 0.0F);
    }

    public static void renderFullBrightNoCull(PoseStack poseStack, BlockState state, Identifier modelLocation,
                                              float angle, float pivotX, float pivotY, float pivotZ,
                                              float axisX, float axisY, float axisZ) {
        renderFullBright(poseStack, state, modelLocation, angle, pivotX, pivotY, pivotZ, axisX, axisY, axisZ, true);
    }

    private static void renderFullBright(PoseStack poseStack, BlockState state, Identifier modelLocation,
                                         float angle, float pivotX, float pivotY, float pivotZ,
                                         float axisX, float axisY, float axisZ, boolean noCull) {
        SubmitNodeCollector submitNodeCollector = currentSession == null ? null : currentSession.collector;
        if (submitNodeCollector == null) {
            return;
        }
        submitParts(poseStack, submitNodeCollector, modelLocation, LightCoordsUtil.FULL_BRIGHT,
            noCull ? WORLD_CUTOUT_NO_CULL_RENDER_TYPE : WORLD_CUTOUT_RENDER_TYPE,
            noCull ? WORLD_TRANSLUCENT_NO_CULL_RENDER_TYPE : WORLD_TRANSLUCENT_RENDER_TYPE, true,
            angle, pivotX, pivotY, pivotZ, axisX, axisY, axisZ);
    }

    public static void renderFullBrightYAxis(PoseStack poseStack, Identifier modelLocation,
                                             float angle, float pivotX, float pivotY, float pivotZ) {
        renderFullBright(poseStack, modelLocation, angle, pivotX, pivotY, pivotZ, 0.0F, 1.0F, 0.0F);
    }

    public static void renderFullBright(PoseStack poseStack, Identifier modelLocation,
                                        float angle, float pivotX, float pivotY, float pivotZ,
                                        float axisX, float axisY, float axisZ) {
        SubmitNodeCollector submitNodeCollector = currentSession == null ? null : currentSession.collector;
        if (submitNodeCollector == null) {
            return;
        }
        submitParts(poseStack, submitNodeCollector, modelLocation, LightCoordsUtil.FULL_BRIGHT,
            ITEM_CUTOUT_RENDER_TYPE, ITEM_TRANSLUCENT_RENDER_TYPE, false,
            angle, pivotX, pivotY, pivotZ, axisX, axisY, axisZ);
    }

    public static void renderAmbientLit(PoseStack poseStack, Level level, BlockPos pos,
                                        BlockState state, Identifier modelLocation,
                                        float angle, float pivotX, float pivotY, float pivotZ,
                                        float axisX, float axisY, float axisZ) {
        renderAmbientLit(poseStack, level, pos, pos, state, modelLocation, angle, pivotX, pivotY, pivotZ, axisX, axisY, axisZ, false);
    }

    public static void renderAmbientLitNoCull(PoseStack poseStack, Level level, BlockPos originPos, BlockPos lightSamplePos,
                                              BlockState state, Identifier modelLocation,
                                              float angle, float pivotX, float pivotY, float pivotZ,
                                              float axisX, float axisY, float axisZ) {
        renderAmbientLit(poseStack, level, originPos, lightSamplePos, state, modelLocation, angle, pivotX, pivotY, pivotZ, axisX, axisY, axisZ, true);
    }

    private static void renderAmbientLit(PoseStack poseStack, Level level, BlockPos originPos, BlockPos lightSamplePos,
                                         BlockState state, Identifier modelLocation,
                                         float angle, float pivotX, float pivotY, float pivotZ,
                                         float axisX, float axisY, float axisZ, boolean noCull) {
        SubmitNodeCollector submitNodeCollector = currentSession == null ? null : currentSession.collector;
        if (submitNodeCollector == null || !(level instanceof ClientLevel clientLevel)) {
            return;
        }
        BlockEntityRenderState worldState = currentSession.state;
        int light = worldState != null && worldState.blockPos.equals(lightSamplePos)
            ? worldState.lightCoords : LevelRenderer.getLightCoords(clientLevel, lightSamplePos);
        submitParts(poseStack, submitNodeCollector, modelLocation, light,
            noCull ? WORLD_CUTOUT_NO_CULL_RENDER_TYPE : WORLD_CUTOUT_RENDER_TYPE,
            noCull ? WORLD_TRANSLUCENT_NO_CULL_RENDER_TYPE : WORLD_TRANSLUCENT_RENDER_TYPE, true,
            angle, pivotX, pivotY, pivotZ, axisX, axisY, axisZ);
    }

    public static void removePosition(int worldId, BlockPos pos) {
        // Geometry is shared across positions and lives until the next model reload.
    }

    public static void clearAll() {
        PocketNodeBatch.clear();
        NodeInstanceBatch.clear();
        GEOMETRY.values().forEach(NodeGeometry::close);
        GEOMETRY.clear();
    }

    public static void renderLitYAxis(PoseStack poseStack, int lightCoords, Identifier modelLocation,
                                      float angle, float pivotX, float pivotY, float pivotZ) {
        renderLit(poseStack, lightCoords, modelLocation, angle, pivotX, pivotY, pivotZ, 0.0F, 1.0F, 0.0F);
    }

    public static void renderLit(PoseStack poseStack, int lightCoords, Identifier modelLocation,
                                 float angle, float pivotX, float pivotY, float pivotZ,
                                 float axisX, float axisY, float axisZ) {
        SubmitNodeCollector submitNodeCollector = currentSession == null ? null : currentSession.collector;
        if (submitNodeCollector == null) {
            return;
        }
        submitParts(poseStack, submitNodeCollector, modelLocation, lightCoords,
            ITEM_CUTOUT_RENDER_TYPE, ITEM_TRANSLUCENT_RENDER_TYPE, false,
            angle, pivotX, pivotY, pivotZ, axisX, axisY, axisZ);
    }

    private static void submitParts(PoseStack stack, SubmitNodeCollector collector, Identifier location, int light,
                                    RenderType cutout, RenderType translucent, boolean world,
                                    float angle, float pivotX, float pivotY, float pivotZ,
                                    float axisX, float axisY, float axisZ) {
        NodeGeometry model = GEOMETRY.computeIfAbsent(location, id -> new NodeGeometry(RotatingBlockModelCache.get(id)));
        stack.pushPose();
        try {
            if (angle != 0.0F) {
                stack.rotateAround(ROTATION.rotationAxis((float) Math.toRadians(angle), axisX, axisY, axisZ), pivotX, pivotY, pivotZ);
            }
            if (!world && PocketNodeBatch.collect(collector, stack, model, cutout, translucent, light)) return;
            boolean batch = world && currentSession.state != null && currentSession.state.breakProgress == null;
            if (!model.cutout.isEmpty() && !(batch && NodeInstanceBatch.add(collector, cutout, model, stack.last(), light))) {
                collector.submitCustomGeometry(stack, cutout, (pose, buffer) -> NodeGeometry.emit(model.cutout, pose, buffer, light));
            }
            if (!model.translucent.isEmpty()) {
                collector.submitCustomGeometry(stack, translucent, (pose, buffer) -> NodeGeometry.emit(model.translucent, pose, buffer, light));
            }
        } finally {
            stack.popPose();
        }
    }

    public static final class RenderSession implements AutoCloseable {
        private final RenderSession previous;
        private final SubmitNodeCollector collector;
        private final BlockEntityRenderState state;

        private RenderSession(RenderSession previous, SubmitNodeCollector collector, BlockEntityRenderState state) {
            this.previous = previous;
            this.collector = collector;
            this.state = state;
        }

        @Override
        public void close() {
            if (currentSession == this) {
                currentSession = previous;
            }
        }
    }
}
