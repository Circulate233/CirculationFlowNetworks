package com.circulation.circulation_networks.handlers;

import com.circulation.circulation_networks.api.node.INode;
import com.circulation.circulation_networks.client.render.PocketNodeBatch;
import com.circulation.circulation_networks.pocket.PocketNodeClientHost;
import com.circulation.circulation_networks.pocket.PocketNodeRecord;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.ObjectList;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import org.jetbrains.annotations.Nullable;

@OnlyIn(Dist.CLIENT)

public final class PocketNodeRenderingHandler {

    public static final PocketNodeRenderingHandler INSTANCE = new PocketNodeRenderingHandler();
    private static final double MAX_RENDER_DISTANCE_SQ = 96.0D * 96.0D;
    private final Int2ObjectMap<Long2ObjectMap<PocketNodeClientHost>> hosts = new Int2ObjectOpenHashMap<>();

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

    private Long2ObjectMap<PocketNodeClientHost> getDimHosts(int dimId) {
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
        Long2ObjectMap<PocketNodeClientHost> dimHosts = hosts.get(world.dimension().location().hashCode());
        return dimHosts == null ? null : dimHosts.get(pack(pos));
    }

    public void setDimensionState(int dimId, ObjectList<PocketNodeRecord> records) {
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

    public void remove(int dimId, BlockPos pos) {
        Long2ObjectMap<PocketNodeClientHost> dimHosts = hosts.get(dimId);
        if (dimHosts == null) {
            return;
        }
        unregisterHost(dimHosts.remove(pack(pos)));
        if (dimHosts.isEmpty()) {
            hosts.remove(dimId);
        }
    }

    public void clearDimension(int dimId) {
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
    public void renderWorldLastEvent(RenderLevelStageEvent event) {
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_TRANSLUCENT_BLOCKS) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer player = mc.player;
        if (player == null || mc.level == null) {
            return;
        }

        int dimId = mc.level.dimension().location().hashCode();
        Long2ObjectMap<PocketNodeClientHost> dimHosts = hosts.get(dimId);
        if (dimHosts == null || dimHosts.isEmpty()) {
            return;
        }

        var cameraPos = event.getCamera().getPosition();
        double cameraX = cameraPos.x;
        double cameraY = cameraPos.y;
        double cameraZ = cameraPos.z;

        try (var batch = new PocketNodeBatch(event.getPoseStack(), mc.renderBuffers().bufferSource())) {
            for (var host : dimHosts.values()) {
                if (host.getRenderStack().isEmpty()) continue;
                BlockPos pos = host.getRecord().getPos();
                double dx = pos.getX() + 0.5D - cameraX;
                double dy = pos.getY() + 0.5D - cameraY;
                double dz = pos.getZ() + 0.5D - cameraZ;
                if (dx * dx + dy * dy + dz * dz <= MAX_RENDER_DISTANCE_SQ) {
                    batch.add(host, dx, dy, dz);
                }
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
