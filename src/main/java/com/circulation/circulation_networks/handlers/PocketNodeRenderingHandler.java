package com.circulation.circulation_networks.handlers;

import com.circulation.circulation_networks.api.node.INode;
import com.circulation.circulation_networks.client.render.PocketNodeBatch;
import com.circulation.circulation_networks.client.render.PocketNodeModelCache;
import com.circulation.circulation_networks.pocket.PocketNodeClientHost;
import com.circulation.circulation_networks.pocket.PocketNodeRecord;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.Object2ObjectMap;
import it.unimi.dsi.fastutil.objects.Object2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.ObjectList;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.Level;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.client.event.SubmitCustomGeometryEvent;
import org.jetbrains.annotations.Nullable;
import org.joml.Quaternionf;
import org.joml.Quaternionfc;

import java.util.IdentityHashMap;

public final class PocketNodeRenderingHandler {

    public static final PocketNodeRenderingHandler INSTANCE = new PocketNodeRenderingHandler();
    private static final double FACE_OFFSET = 0.501D;
    private static final Quaternionfc[] FACE_ROTATIONS = createFaceRotations();
    private static final double MAX_RENDER_DISTANCE_SQ = 96.0D * 96.0D;
    private final Object2ObjectMap<String, Long2ObjectMap<PocketNodeClientHost>> hosts = new Object2ObjectOpenHashMap<>();

    private PocketNodeRenderingHandler() {
    }

    private static void unregisterHost(PocketNodeClientHost host) {
        if (host != null) {
            host.invalidateNode();
        }
    }

    private static long pack(BlockPos pos) {
        return pos.asLong();
    }

    private static Quaternionfc[] createFaceRotations() {
        Quaternionfc[] rotations = new Quaternionfc[Direction.values().length];
        rotations[Direction.DOWN.ordinal()] = Axis.XP.rotationDegrees(90).mul(Axis.ZP.rotationDegrees(180));
        rotations[Direction.UP.ordinal()] = Axis.XP.rotationDegrees(-90);
        rotations[Direction.NORTH.ordinal()] = Axis.YP.rotationDegrees(180);
        rotations[Direction.SOUTH.ordinal()] = new Quaternionf();
        rotations[Direction.WEST.ordinal()] = Axis.YP.rotationDegrees(-90);
        rotations[Direction.EAST.ordinal()] = Axis.YP.rotationDegrees(90);
        return rotations;
    }

    private static void place(PoseStack stack, Direction face, double x, double y, double z, boolean gui3d) {
        if (face == null) face = Direction.UP;
        stack.translate(x + face.getStepX() * FACE_OFFSET, y + face.getStepY() * FACE_OFFSET, z + face.getStepZ() * FACE_OFFSET);
        stack.mulPose(FACE_ROTATIONS[face.ordinal()]);
        stack.scale(0.5F, 0.5F, gui3d ? 0.001F : 0.5F);
    }

    private Long2ObjectMap<PocketNodeClientHost> getDimHosts(String dimId) {
        return hosts.computeIfAbsent(dimId, ignored -> new Long2ObjectOpenHashMap<>());
    }

    @Nullable
    private PocketNodeClientHost getHost(
        Level world,
        BlockPos pos
    ) {
        if (pos == null) {
            return null;
        }
        Long2ObjectMap<PocketNodeClientHost> dimHosts = hosts.get(world.dimension().identifier().toString());
        return dimHosts == null ? null : dimHosts.get(pack(pos));
    }

    public void setDimensionState(String dimId, ObjectList<PocketNodeRecord> records) {
        clearDimension(dimId);
        for (var record : records) {
            add(record);
        }
    }

    public void add(PocketNodeRecord record) {
        long posLong = pack(record.pos());
        Long2ObjectMap<PocketNodeClientHost> dimHosts = getDimHosts(record.dimensionId());
        unregisterHost(dimHosts.put(posLong, new PocketNodeClientHost(record)));
    }

    public void remove(String dimId, BlockPos pos) {
        Long2ObjectMap<PocketNodeClientHost> dimHosts = hosts.get(dimId);
        if (dimHosts == null) {
            return;
        }
        unregisterHost(dimHosts.remove(pack(pos)));
        if (dimHosts.isEmpty()) {
            hosts.remove(dimId);
        }
    }

    public void clearDimension(String dimId) {
        Long2ObjectMap<PocketNodeClientHost> dimHosts = hosts.remove(dimId);
        if (dimHosts == null) {
            return;
        }
        for (var host : dimHosts.values()) {
            unregisterHost(host);
        }
    }

    public void clear() {
        for (var dimHosts : hosts.values()) {
            for (var host : dimHosts.values()) {
                unregisterHost(host);
            }
        }
        hosts.clear();
    }

    @SubscribeEvent
    public void renderWorldLastEvent(SubmitCustomGeometryEvent event) {
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer player = mc.player;
        if (player == null || mc.level == null) {
            return;
        }

        String dimId = mc.level.dimension().identifier().toString();
        Long2ObjectMap<PocketNodeClientHost> dimHosts = hosts.get(dimId);
        if (dimHosts == null || dimHosts.isEmpty()) {
            return;
        }

        var cameraPos = mc.gameRenderer.getMainCamera().position();
        double cameraX = cameraPos.x;
        double cameraY = cameraPos.y;
        double cameraZ = cameraPos.z;

        var batch = new PocketNodeBatch(event.getSubmitNodeCollector());
        var poseStack = event.getPoseStack();
        // Hosts use plain, single-item stacks. Resolve each kind once per frame so dynamic models still update.
        var frameModels = new IdentityHashMap<Item, ItemStackRenderState>();
        for (var host : dimHosts.values()) {
            if (host.getRenderStack().isEmpty()) {
                continue;
            }
            BlockPos pos = host.getRecord().getPos();
            double dx = pos.getX() + 0.5D - cameraX;
            double dy = pos.getY() + 0.5D - cameraY;
            double dz = pos.getZ() + 0.5D - cameraZ;
            if (dx * dx + dy * dy + dz * dz > MAX_RENDER_DISTANCE_SQ) {
                continue;
            }
            var stack = host.getRenderStack();
            var itemState = frameModels.get(stack.getItem());
            if (itemState == null) {
                itemState = PocketNodeModelCache.get(stack);
                frameModels.put(stack.getItem(), itemState);
            }
            if (itemState.isEmpty()) continue;
            poseStack.pushPose();
            try {
                place(poseStack, host.getRecord().getAttachmentFace(), dx, dy, dz, host.isGui3d());
                batch.submit(itemState, poseStack, host.getRecord().getAttachmentFace());
            } finally {
                poseStack.popPose();
            }
        }
    }

    @Nullable
    public INode getNode(
        Level world,
        BlockPos pos
    ) {
        PocketNodeClientHost host = getHost(world, pos);
        return host == null ? null : host.getNode(world);
    }
}
