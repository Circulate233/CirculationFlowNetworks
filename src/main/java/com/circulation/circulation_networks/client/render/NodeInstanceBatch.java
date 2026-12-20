package com.circulation.circulation_networks.client.render;

import com.circulation.circulation_networks.CirculationFlowNetworks;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.logging.LogUtils;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.BindGroupLayout;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.pipeline.UniformType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.DynamicGpuDataStorage;
import net.minecraft.client.renderer.DynamicGpuDataStorageMapped;
import net.minecraft.client.renderer.Sheets;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.rendertype.PreparedRenderType;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.resources.Identifier;
import net.minecraft.util.LightCoordsUtil;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.IdentityHashMap;

public final class NodeInstanceBatch {
    // std140: mat4, three padded columns of mat3, then vec4 light coordinates.
    static final int STRIDE = 32;
    static final int PAGE_SIZE = 64;
    private static final Layer POCKET = new Layer(Sheets.cutoutBlockItemSheet(), "pocket_instances", true);
    private static final Layer CULLED = new Layer(RenderTypes.entityCutoutCull(Sheets.BLOCKS_MAPPER.sheet()), "node_instances_cull");
    private static final Layer TWO_SIDED = new Layer(RenderTypes.entityCutout(Sheets.BLOCKS_MAPPER.sheet()), "node_instances_no_cull");
    private static DynamicGpuDataStorage<Page> uniforms;
    private static SubmitNodeCollector worldCollector;

    private NodeInstanceBatch() {
    }

    public static void begin(SubmitNodeCollector collector) {
        OverlayInstances.endFrame();
        // Rotating the uniform ring inserts a fence, which must be outside the level render pass.
        if (CULLED.slices != null || TWO_SIDED.slices != null || POCKET.slices != null) {
            uniforms.endFrame();
        }
        CULLED.resetFrame();
        TWO_SIDED.resetFrame();
        POCKET.resetFrame();
        worldCollector = collector;
    }

    static boolean add(SubmitNodeCollector collector, RenderType type, NodeGeometry mesh, PoseStack.Pose pose, int light) {
        if (collector != worldCollector || RenderSystem.getScissorStateForRenderTypeDraws().enabled()) {
            return false;
        }
        Layer layer = type == POCKET.type ? POCKET : type == CULLED.type ? CULLED : TWO_SIDED;
        return layer.type == type && layer.add(mesh, pose, light);
    }

    public static void prepare() {
        worldCollector = null;
        CULLED.prepare();
        TWO_SIDED.prepare();
        POCKET.prepare();
    }

    public static void flush(RenderLevelStageEvent.AfterOpaqueFeatures event) {
        CULLED.draw(event.getRenderPass());
        TWO_SIDED.draw(event.getRenderPass());
        POCKET.draw(event.getRenderPass());
    }

    static void clear() {
        OverlayInstances.clear();
        worldCollector = null;
        CULLED.clear();
        TWO_SIDED.clear();
        POCKET.clear();
        if (uniforms != null) {
            uniforms.close();
            uniforms = null;
        }
    }

    private static final class Layer {
        final RenderType type;
        final RenderPipeline pipeline;
        final Identifier vanillaShader;
        final IdentityHashMap<NodeGeometry, Group> groups = new IdentityHashMap<>();
        final ArrayList<Group> active = new ArrayList<>();
        Boolean supported;
        final ArrayList<Page> pages = new ArrayList<>();
        private GpuBufferSlice[] slices;
        private PreparedRenderType prepared;
        private int largestMesh;

        Layer(RenderType type, String name) {
            this(type, name, false);
        }

        Layer(RenderType type, String name, boolean pocket) {
            this.type = type;
            vanillaShader = Identifier.withDefaultNamespace(pocket ? "shaders/core/item.vsh" : "shaders/core/entity.vsh");
            pipeline = type.pipeline().toBuilder()
                .withLocation(Identifier.fromNamespaceAndPath(CirculationFlowNetworks.MOD_ID, name))
                .withVertexShader(Identifier.fromNamespaceAndPath(CirculationFlowNetworks.MOD_ID, pocket ? "core/pocket_instances" : "core/node_instances"))
                .withBindGroupLayout(BindGroupLayout.builder().withUniform("NodeInstances", UniformType.UNIFORM_BUFFER).build()).build();
        }

        boolean add(NodeGeometry mesh, PoseStack.Pose pose, int light) {
            // Probe this optional pipeline lazily. A driver rejecting it must not abort resource reload.
            if (Boolean.FALSE.equals(supported)) {
                return false;
            }
            Group group = groups.get(mesh);
            if (group == null) {
                try {
                    if (supported == null) {
                        var resources = Minecraft.getInstance().getResourceManager();
                        supported = !ModList.get().isLoaded("iris") && resources.getResource(vanillaShader)
                            .map(resource -> resource.sourcePackId().equals("vanilla")).orElse(false)
                            && RenderSystem.getCompiledPipelineNullable(pipeline) != null;
                        if (!supported) {
                            return false;
                        }
                    }
                    if (uniforms == null) {
                        uniforms = new DynamicGpuDataStorageMapped<>("CFN node instances", PAGE_SIZE * STRIDE * Float.BYTES, GpuBuffer.USAGE_UNIFORM, 8);
                    }
                    group = new Group(mesh.vertices(), mesh.cutout.size() * 6);
                    groups.put(mesh, group);
                } catch (RuntimeException failure) {
                    LogUtils.getLogger().warn("Using vanilla node rendering for {}", pipeline.getLocation(), failure);
                    supported = false;
                    return false;
                }
            }
            if (group.count == 0) {
                active.add(group);
            }
            group.add(pose, light);
            return true;
        }

        void prepare() {
            if (active.isEmpty()) {
                return;
            }
            for (Group group : active) {
                largestMesh = Math.max(largestMesh, group.indices);
                for (int base = 0; base < group.count; base += PAGE_SIZE) {
                    pages.add(new Page(group, base, Math.min(PAGE_SIZE, group.count - base)));
                }
            }
            slices = uniforms.writeData(pages.toArray(Page[]::new));
            prepared = type.prepare();
            RenderSystem.getSequentialBuffer(PrimitiveTopology.QUADS).getBuffer(largestMesh);
        }

        void draw(RenderPass pass) {
            if (slices == null) return;
            var sequence = RenderSystem.getSequentialBuffer(PrimitiveTopology.QUADS);
            var indices = sequence.getBuffer(largestMesh);
            pass.setPipeline(RenderSystem.getCompiledPipeline(pipeline));
            RenderSystem.bindDefaultUniforms(pass);
            pass.setUniform("DynamicTransforms", prepared.dynamicTransforms());
            prepared.textures().forEach(texture -> pass.setUniform(texture.name(), texture.textureView(), texture.sampler()));
            pass.setIndexBuffer(indices, sequence.type());
            for (int i = 0; i < pages.size(); i++) {
                Page page = pages.get(i);
                pass.setVertexBuffer(0, page.group.vertices.slice());
                pass.setUniform("NodeInstances", slices[i]);
                pass.drawIndexed(page.group.indices, page.count, 0, 0, 0);
            }
        }

        void resetFrame() {
            for (var group : active) {
                group.count = 0;
            }
            active.clear();
            pages.clear();
            largestMesh = 0;
            slices = null;
            prepared = null;
        }

        void clear() {
            resetFrame();
            groups.clear();
            supported = null;
        }
    }

    private static final class Group {
        final GpuBuffer vertices;
        final int indices;
        float[] instances = new float[8 * STRIDE];
        int count;

        Group(GpuBuffer vertices, int indices) {
            this.vertices = vertices;
            this.indices = indices;
        }

        void add(PoseStack.Pose pose, int light) {
            int offset = count * STRIDE;
            if (instances.length == offset) {
                instances = Arrays.copyOf(instances, instances.length * 2);
            }
            pose.pose().get(instances, offset);
            var normal = pose.normal();
            instances[offset + 16] = normal.m00();
            instances[offset + 17] = normal.m01();
            instances[offset + 18] = normal.m02();
            instances[offset + 20] = normal.m10();
            instances[offset + 21] = normal.m11();
            instances[offset + 22] = normal.m12();
            instances[offset + 24] = normal.m20();
            instances[offset + 25] = normal.m21();
            instances[offset + 26] = normal.m22();
            instances[offset + 28] = LightCoordsUtil.smoothBlock(light);
            instances[offset + 29] = LightCoordsUtil.smoothSky(light);
            count++;
        }
    }

    private record Page(Group group, int base, int count) implements DynamicGpuDataStorage.DynamicGpuData {
        @Override
        public void write(ByteBuffer buffer) {
            buffer.order(ByteOrder.nativeOrder()).asFloatBuffer().put(group.instances, base * STRIDE, count * STRIDE);
        }
    }
}
