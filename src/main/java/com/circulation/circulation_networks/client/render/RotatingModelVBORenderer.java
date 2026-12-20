package com.circulation.circulation_networks.client.render;

import it.unimi.dsi.fastutil.objects.Reference2ReferenceOpenHashMap;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexBuffer;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.VertexFormat;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.objects.Object2ObjectMap;
import it.unimi.dsi.fastutil.objects.Object2ObjectOpenHashMap;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.BlockDestructionProgress;
import net.minecraft.util.RandomSource;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.level.BlockAndTintGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;
import net.neoforged.neoforge.client.model.data.ModelData;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.lwjgl.opengl.GL;
import net.neoforged.neoforge.client.event.RegisterShadersEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import com.circulation.circulation_networks.CirculationFlowNetworks;
import java.io.IOException;

import java.util.List;
import java.util.Map;
import java.util.SortedSet;

@OnlyIn(Dist.CLIENT)
public final class RotatingModelVBORenderer {

    private static final Direction[] DIRECTIONS = Direction.values();

    // Plugins can return a new, equal location each frame. Only the fixed part lists use identity.
    private static final Map<ResourceLocation, VertexBuffer> FULL_BRIGHT_VBOS = new Object2ObjectOpenHashMap<>();
    private static final Map<List<ModelPart>, VertexBuffer> FULL_BRIGHT_GROUP_VBOS = new Reference2ReferenceOpenHashMap<>();
    private static final Object2ObjectMap<AmbientVBOKey, CachedVBO> AMBIENT_VBOS = new Object2ObjectOpenHashMap<>();
    private static final Object2ObjectMap<AmbientLightKey, CachedLightSignature> AMBIENT_LIGHT_SIGNATURES = new Object2ObjectOpenHashMap<>();
    private static final Quaternionf ROTATION = new Quaternionf();
    private static final Matrix4f RENDER_SESSION_MODEL_VIEW = new Matrix4f();
    private static final Matrix4f DRAW_MODEL_VIEW = new Matrix4f();
    private static int renderSessionDepth;
    private static boolean sessionShaderBound;
    private static ShaderInstance renderSessionShader;

    private RotatingModelVBORenderer() {
    }

    public static void registerInstanceShader(RegisterShadersEvent event) {
        OverlayRenderer.registerShaders(event);
        ModernNodeInstances.setShader(null);
        if (!Lwjgl3NodeInstanceStream.supportsInstancing()
            || !(GL.getCapabilities().OpenGL33 || GL.getCapabilities().GL_ARB_explicit_attrib_location)) return;
        var resources = event.getResourceProvider();
        var vanillaVertex = resources.getResource(ResourceLocation.fromNamespaceAndPath("minecraft", "shaders/core/rendertype_cutout.vsh"));
        if (vanillaVertex.isEmpty() || !vanillaVertex.get().sourcePackId().equals("vanilla")) return;
        try {
            event.registerShader(new ShaderInstance(resources,
                ResourceLocation.fromNamespaceAndPath(CirculationFlowNetworks.MOD_ID, "node_instances"), DefaultVertexFormat.BLOCK),
                ModernNodeInstances::setShader);
        } catch (IOException | RuntimeException failure) {
            CirculationFlowNetworks.LOGGER.warn("Node instance shader unavailable, using single mesh draws", failure);
        }
    }

    public static void onRenderStage(RenderLevelStageEvent event) {
        if (event.getStage() == RenderLevelStageEvent.Stage.AFTER_ENTITIES) ModernNodeInstances.begin();
        if (event.getStage() == RenderLevelStageEvent.Stage.AFTER_BLOCK_ENTITIES) ModernNodeInstances.flush();
    }

    static void prepareInstanceShader(ShaderInstance shader, Matrix4f worldView) {
        prepareDrawState(shader);
        shader.setSampler("Sampler0", RenderSystem.getShaderTexture(0));
        shader.setSampler("Sampler2", RenderSystem.getShaderTexture(2));
        shader.MODEL_VIEW_MATRIX.set(worldView);
        shader.PROJECTION_MATRIX.set(RenderSystem.getProjectionMatrix());
        shader.COLOR_MODULATOR.set(RenderSystem.getShaderColor());
        shader.FOG_START.set(RenderSystem.getShaderFogStart());
        shader.FOG_END.set(RenderSystem.getShaderFogEnd());
        shader.FOG_COLOR.set(RenderSystem.getShaderFogColor());
        shader.FOG_SHAPE.set(RenderSystem.getShaderFogShape().getIndex());
        shader.apply();
    }

    static void finishInstanceDraw() {
        RenderSystem.enableCull();
    }

    public static RenderSession beginRenderSession() {
        ShaderInstance shader = GameRenderer.getRendertypeCutoutShader();
        if (shader == null) {
            return RenderSession.NOOP;
        }
        if (renderSessionDepth++ == 0) {
            renderSessionShader = shader;
            if (!ModernNodeInstances.collecting()) {
                RENDER_SESSION_MODEL_VIEW.set(RenderSystem.getModelViewMatrix());
                prepareDrawState(shader);
            }
        }
        return new RenderSession(true);
    }

    public static void renderFullBrightYAxis(
        PoseStack poseStack, BlockState state, ResourceLocation modelLocation,
        float angle, float pivotX, float pivotY, float pivotZ
    ) {
        renderFullBright(poseStack, state, modelLocation, angle, pivotX, pivotY, pivotZ, 0.0F, 1.0F, 0.0F);
    }

    public static void renderFullBright(
        PoseStack poseStack, BlockState state, ResourceLocation modelLocation,
        float angle, float pivotX, float pivotY, float pivotZ,
        float axisX, float axisY, float axisZ
    ) {
        VertexBuffer vbo = FULL_BRIGHT_VBOS.get(modelLocation);
        if (vbo == null) {
            vbo = buildFullBrightVBO(state, List.of(new ModelPart(modelLocation, 0)));
            FULL_BRIGHT_VBOS.put(modelLocation, vbo);
        }
        drawVBO(vbo, poseStack, angle, pivotX, pivotY, pivotZ, axisX, axisY, axisZ);
    }

    record ModelPart(ResourceLocation location, double yOffset) {}

    static void renderFullBrightGroup(PoseStack poseStack, BlockState state, List<ModelPart> parts, float angle, float center) {
        VertexBuffer vbo = FULL_BRIGHT_GROUP_VBOS.get(parts);
        if (vbo == null) {
            vbo = buildFullBrightVBO(state, parts);
            FULL_BRIGHT_GROUP_VBOS.put(parts, vbo);
        }
        drawVBO(vbo, poseStack, angle, center, center, center, 0, 1, 0);
    }

    public static void renderLitPair(
        PoseStack poseStack, BlockAndTintGetter level, BlockPos originPos, BlockPos lightSamplePos,
        BlockState state, ResourceLocation base, ResourceLocation emissive,
        float angle, float pivotX, float pivotY, float pivotZ
    ) {
        AmbientVBOKey key = new AmbientVBOKey(System.identityHashCode(level), originPos.immutable(),
            lightSamplePos.immutable(), base, emissive);
        int lightSig = resolveLightSignature(level, originPos, lightSamplePos, state);
        CachedVBO cached = AMBIENT_VBOS.get(key);
        if (cached == null || cached.lightSignature != lightSig) {
            VertexBuffer vbo = buildLitPair(level, lightSamplePos, state, base, emissive);
            if (cached != null) ModernNodeInstances.release(cached.vbo);
            cached = new CachedVBO(vbo, lightSig);
            AMBIENT_VBOS.put(key, cached);
        }
        drawVBO(cached.vbo, poseStack, angle, pivotX, pivotY, pivotZ, 0, 1, 0);
    }

    public static void removePosition(int worldId, BlockPos pos) {
        var iter = AMBIENT_VBOS.entrySet().iterator();
        while (iter.hasNext()) {
            var entry = iter.next();
            AmbientVBOKey k = entry.getKey();
            if (k.worldId == worldId && k.originPos.equals(pos)) {
                ModernNodeInstances.release(entry.getValue().vbo);
                iter.remove();
            }
        }
        var lightIter = AMBIENT_LIGHT_SIGNATURES.entrySet().iterator();
        while (lightIter.hasNext()) {
            var entry = lightIter.next();
            AmbientLightKey key = entry.getKey();
            if (key.worldId == worldId && key.originPos.equals(pos)) {
                lightIter.remove();
            }
        }
    }

    public static void clearAll() {
        OverlayRenderer.clear();
        ModernNodeInstances.clear();
        FULL_BRIGHT_VBOS.values().forEach(ModernNodeInstances::release);
        FULL_BRIGHT_VBOS.clear();
        FULL_BRIGHT_GROUP_VBOS.values().forEach(ModernNodeInstances::release);
        FULL_BRIGHT_GROUP_VBOS.clear();
        for (CachedVBO cached : AMBIENT_VBOS.values()) {
            ModernNodeInstances.release(cached.vbo);
        }
        AMBIENT_VBOS.clear();
        AMBIENT_LIGHT_SIGNATURES.clear();
    }

    private static void drawVBO(
        VertexBuffer vbo, PoseStack poseStack,
        float angle, float pivotX, float pivotY, float pivotZ,
        float axisX, float axisY, float axisZ
    ) {
        if (vbo.getFormat() == null) return;
        ShaderInstance shader = renderSessionShader;
        boolean standaloneDraw = shader == null;
        if (standaloneDraw) {
            shader = GameRenderer.getRendertypeCutoutShader();
            if (shader == null) return;
            prepareDrawState(shader);
        }

        poseStack.pushPose();
        poseStack.translate(pivotX, pivotY, pivotZ);
        ROTATION.rotationAxis((float) Math.toRadians(angle), axisX, axisY, axisZ);
        poseStack.mulPose(ROTATION);
        poseStack.translate(-pivotX, -pivotY, -pivotZ);

        if (!standaloneDraw && ModernNodeInstances.collecting()) {
            ModernNodeInstances.add(vbo, poseStack.last().pose());
            poseStack.popPose();
            return;
        }

        Matrix4f modelView = standaloneDraw
            ? DRAW_MODEL_VIEW.set(RenderSystem.getModelViewMatrix())
            : DRAW_MODEL_VIEW.set(RENDER_SESSION_MODEL_VIEW);
        modelView.mul(poseStack.last().pose());

        vbo.bind();
        if (standaloneDraw) {
            vbo.drawWithShader(modelView, RenderSystem.getProjectionMatrix(), shader);
        } else {
            if (!sessionShaderBound) {
                shader.setDefaultUniforms(VertexFormat.Mode.QUADS, modelView, RenderSystem.getProjectionMatrix(), Minecraft.getInstance().getWindow());
                shader.apply();
                sessionShaderBound = true;
            } else if (shader.MODEL_VIEW_MATRIX != null) {
                shader.MODEL_VIEW_MATRIX.set(modelView);
                shader.MODEL_VIEW_MATRIX.upload();
            }
            vbo.draw();
        }

        if (standaloneDraw) {
            finishStandaloneDraw();
        }
        poseStack.popPose();
    }

    private static void prepareDrawState(ShaderInstance shader) {
        RenderSystem.setShader(() -> shader);
        RenderSystem.setShaderTexture(0, InventoryMenu.BLOCK_ATLAS);
        RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);
        Minecraft.getInstance().gameRenderer.lightTexture().turnOnLightLayer();
        RenderSystem.enableDepthTest();
        RenderSystem.depthFunc(515);
        RenderSystem.depthMask(true);
        RenderSystem.disableCull();
    }

    private static void finishStandaloneDraw() {
        VertexBuffer.unbind();
        RenderSystem.enableCull();
    }

    private static void endRenderSession() {
        if (renderSessionDepth <= 0) {
            return;
        }
        if (--renderSessionDepth > 0) {
            return;
        }
        if (ModernNodeInstances.collecting()) {
            renderSessionShader = null;
            return;
        }
        if (sessionShaderBound) {
            renderSessionShader.clear();
            sessionShaderBound = false;
        }
        renderSessionShader = null;
        VertexBuffer.unbind();
        RenderSystem.enableCull();
    }

    private static VertexBuffer buildFullBrightVBO(BlockState state, List<ModelPart> parts) {
        try (ByteBufferBuilder byteBuffer = new ByteBufferBuilder(4096)) {
            BufferBuilder builder = new BufferBuilder(byteBuffer, VertexFormat.Mode.QUADS, DefaultVertexFormat.BLOCK);

            PoseStack pose = new PoseStack();
            var modelRenderer = Minecraft.getInstance().getBlockRenderer().getModelRenderer();
            for (ModelPart part : parts) {
                pose.pushPose();
                pose.translate(0, part.yOffset, 0);
                modelRenderer.renderModel(pose.last(), builder, state, RotatingBlockModelCache.get(part.location),
                    1.0F, 1.0F, 1.0F, LightTexture.FULL_BRIGHT, OverlayTexture.NO_OVERLAY, ModelData.EMPTY, null);
                pose.popPose();
            }

            return upload(builder.build());
        }
    }

    private static VertexBuffer buildLitPair(
        BlockAndTintGetter level, BlockPos pos, BlockState state, ResourceLocation modelLocation, ResourceLocation emissive
    ) {
        BakedModel model = RotatingBlockModelCache.get(modelLocation);
        try (ByteBufferBuilder byteBuffer = new ByteBufferBuilder(4096)) {
            BufferBuilder builder = new BufferBuilder(byteBuffer, VertexFormat.Mode.QUADS, DefaultVertexFormat.BLOCK);

            PoseStack identity = new PoseStack();
            Minecraft.getInstance().getBlockRenderer().getModelRenderer().tesselateBlock(
                level, model, state, pos, identity, builder, false,
                RandomSource.create(), 42L, OverlayTexture.NO_OVERLAY, ModelData.EMPTY, null
            );

            Minecraft.getInstance().getBlockRenderer().getModelRenderer().renderModel(
                identity.last(), builder, state, RotatingBlockModelCache.get(emissive),
                1.0F, 1.0F, 1.0F, LightTexture.FULL_BRIGHT, OverlayTexture.NO_OVERLAY, ModelData.EMPTY, null
            );

            return upload(builder.build());
        }
    }

    private static VertexBuffer upload(MeshData mesh) {
        if (mesh == null) return new VertexBuffer(VertexBuffer.Usage.STATIC);
        return ModernNodeInstances.retain(mesh.vertexBuffer(), mesh.drawState().indexCount(),
            () -> uploadNew(mesh), mesh::close);
    }

    static VertexBuffer uploadNew(MeshData mesh) {
        VertexBuffer vbo = new VertexBuffer(VertexBuffer.Usage.STATIC);
        try {
            vbo.bind();
            vbo.upload(mesh);
            return vbo;
        } catch (RuntimeException | Error failure) {
            vbo.close();
            throw failure;
        } finally {
            VertexBuffer.unbind();
        }
    }

    private static int resolveLightSignature(BlockAndTintGetter level, BlockPos originPos, BlockPos lightSamplePos, BlockState state) {
        if (!(level instanceof Level)) {
            return computeLightSignature(level, lightSamplePos, state);
        }

        AmbientLightKey key = new AmbientLightKey(System.identityHashCode(level), originPos.immutable(), lightSamplePos.immutable());
        long clientTicks = ClientAnimationTicker.ticks();
        int stateHash = state.hashCode();
        CachedLightSignature cached = AMBIENT_LIGHT_SIGNATURES.get(key);
        if (cached != null && cached.clientTicks == clientTicks && cached.stateHash == stateHash) {
            return cached.signature;
        }

        int signature = computeLightSignature(level, lightSamplePos, state);
        AMBIENT_LIGHT_SIGNATURES.put(key, new CachedLightSignature(clientTicks, stateHash, signature));
        return signature;
    }

    private static int computeLightSignature(BlockAndTintGetter level, BlockPos pos, BlockState state) {
        int signature = state.hashCode();
        signature = 31 * signature + LevelRenderer.getLightColor(level, pos);
        for (Direction dir : DIRECTIONS) {
            BlockPos sidePos = pos.relative(dir);
            BlockState sideState = level.getBlockState(sidePos);
            signature = 31 * signature + LevelRenderer.getLightColor(level, sidePos);
            signature = 31 * signature + (sideState.canOcclude() ? 1 : 0);
        }
        return signature;
    }

    public static boolean useEngineBuffer(BlockPos pos, MultiBufferSource bufferSource) {
        ShaderInstance shader = GameRenderer.getRendertypeCutoutShader();
        return bufferSource != Minecraft.getInstance().renderBuffers().bufferSource()
            || bufferSource.getClass() != MultiBufferSource.BufferSource.class || ModernNodeInstances.differentView() || shader == null
            || shader.getClass() != ShaderInstance.class || !GL.getCapabilities().OpenGL32 || getDestroyStage(pos) >= 0;
    }

    private static int getDestroyStage(BlockPos pos) {
        LevelRenderer levelRenderer = Minecraft.getInstance().levelRenderer;
        Long2ObjectMap<SortedSet<BlockDestructionProgress>> progress = levelRenderer.destructionProgress;
        SortedSet<BlockDestructionProgress> set = progress.get(pos.asLong());
        if (set == null || set.isEmpty()) {
            return -1;
        }
        return set.last().getProgress();
    }

    public static void renderFullBrightThroughBufferSource(
        PoseStack poseStack, MultiBufferSource bufferSource,
        BlockState state, ResourceLocation modelLocation,
        float angle, float pivotX, float pivotY, float pivotZ,
        float axisX, float axisY, float axisZ
    ) {
        BakedModel model = RotatingBlockModelCache.get(modelLocation);
        VertexConsumer consumer = bufferSource.getBuffer(RenderType.cutout());

        poseStack.pushPose();
        poseStack.translate(pivotX, pivotY, pivotZ);
        ROTATION.rotationAxis((float) Math.toRadians(angle), axisX, axisY, axisZ);
        poseStack.mulPose(ROTATION);
        poseStack.translate(-pivotX, -pivotY, -pivotZ);

        Minecraft.getInstance().getBlockRenderer().getModelRenderer().renderModel(
            poseStack.last(), consumer, state, model,
            1.0F, 1.0F, 1.0F, LightTexture.FULL_BRIGHT, OverlayTexture.NO_OVERLAY,
            ModelData.EMPTY, RenderType.cutout()
        );

        poseStack.popPose();
    }

    public static void renderFullBrightYAxisThroughBufferSource(
        PoseStack poseStack, MultiBufferSource bufferSource,
        BlockState state, ResourceLocation modelLocation,
        float angle, float pivotX, float pivotY, float pivotZ
    ) {
        renderFullBrightThroughBufferSource(
            poseStack, bufferSource, state, modelLocation,
            angle, pivotX, pivotY, pivotZ, 0.0F, 1.0F, 0.0F
        );
    }

    public static void renderAmbientLitThroughBufferSource(
        PoseStack poseStack, MultiBufferSource bufferSource,
        BlockAndTintGetter level, BlockPos pos,
        BlockState state, ResourceLocation modelLocation,
        float angle, float pivotX, float pivotY, float pivotZ,
        float axisX, float axisY, float axisZ
    ) {
        renderAmbientLitThroughBufferSourceAt(poseStack, bufferSource, level, pos, state, modelLocation, angle, pivotX, pivotY, pivotZ, axisX, axisY, axisZ);
    }

    public static void renderAmbientLitThroughBufferSourceAt(
        PoseStack poseStack, MultiBufferSource bufferSource,
        BlockAndTintGetter level, BlockPos lightSamplePos,
        BlockState state, ResourceLocation modelLocation,
        float angle, float pivotX, float pivotY, float pivotZ,
        float axisX, float axisY, float axisZ
    ) {
        BakedModel model = RotatingBlockModelCache.get(modelLocation);
        VertexConsumer consumer = bufferSource.getBuffer(RenderType.cutout());

        poseStack.pushPose();
        poseStack.translate(pivotX, pivotY, pivotZ);
        ROTATION.rotationAxis((float) Math.toRadians(angle), axisX, axisY, axisZ);
        poseStack.mulPose(ROTATION);
        poseStack.translate(-pivotX, -pivotY, -pivotZ);

        Minecraft.getInstance().getBlockRenderer().getModelRenderer().tesselateBlock(
            level, model, state, lightSamplePos, poseStack, consumer, false,
            RandomSource.create(), 42L, OverlayTexture.NO_OVERLAY,
            ModelData.EMPTY, RenderType.cutout()
        );

        poseStack.popPose();
    }

    private record AmbientVBOKey(int worldId, BlockPos originPos, BlockPos lightSamplePos,
                                 ResourceLocation base, ResourceLocation emissive) {
    }

    private record CachedVBO(VertexBuffer vbo, int lightSignature) {
    }

    private record AmbientLightKey(int worldId, BlockPos originPos, BlockPos lightSamplePos) {
    }

    private record CachedLightSignature(long clientTicks, int stateHash, int signature) {
    }

    public static final class RenderSession implements AutoCloseable {

        private static final RenderSession NOOP = new RenderSession(false);

        private final boolean active;
        private boolean closed;

        private RenderSession(boolean active) {
            this.active = active;
        }

        @Override
        public void close() {
            if (closed || !active) {
                return;
            }
            closed = true;
            endRenderSession();
        }
    }
}
