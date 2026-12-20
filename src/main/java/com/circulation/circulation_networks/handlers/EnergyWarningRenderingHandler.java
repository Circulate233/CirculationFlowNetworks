package com.circulation.circulation_networks.handlers;

import com.circulation.circulation_networks.CFNConfig;
import com.circulation.circulation_networks.client.render.ClientAnimationTicker;
import com.circulation.circulation_networks.client.render.OverlayBatch;
import com.circulation.circulation_networks.client.render.OverlayRenderer;
import com.circulation.circulation_networks.gui.component.base.AtlasRegion;
import com.circulation.circulation_networks.gui.component.base.ComponentAtlas;
import it.unimi.dsi.fastutil.longs.LongCollection;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import it.unimi.dsi.fastutil.objects.Object2LongOpenHashMap;
import it.unimi.dsi.fastutil.objects.Object2ObjectMap;
import it.unimi.dsi.fastutil.objects.Object2ObjectOpenHashMap;
import net.minecraft.client.Minecraft;
import net.minecraft.util.math.BlockPos;
import net.minecraftforge.client.event.RenderWorldLastEvent;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
import net.minecraftforge.fml.relauncher.Side;
import net.minecraftforge.fml.relauncher.SideOnly;

import java.util.Objects;

@SideOnly(Side.CLIENT)
public final class EnergyWarningRenderingHandler {

    public static final EnergyWarningRenderingHandler INSTANCE = new EnergyWarningRenderingHandler();
    private static final long SNAPSHOT_TTL_TICKS = 200L;
    private static final double MAX_RENDER_DISTANCE_SQ = 48.0D * 48.0D;
    private static final float ICON_SIZE = 0.375F;
    private static final double ICON_HEIGHT = 1.25D;
    private final OverlayBatch icons = new OverlayBatch(OverlayBatch.Shape.ICON);
    private final Object2ObjectMap<String, LongSet> warnings = new Object2ObjectOpenHashMap<>();
    private final Object2LongOpenHashMap<String> revisions = new Object2LongOpenHashMap<>();
    private final Object2LongOpenHashMap<String> snapshotTicks = new Object2LongOpenHashMap<>();
    private long sessionGeneration = Long.MIN_VALUE;

    private EnergyWarningRenderingHandler() {
        revisions.defaultReturnValue(Long.MIN_VALUE);
    }

    /** Reject stale snapshots and recheck the option after the network-to-client thread handoff. */
    public void applySnapshot(String dimensionKey, long session, long revision, LongCollection positions) {
        if (!enabled()) return;
        Objects.requireNonNull(dimensionKey, "dimensionKey");
        Objects.requireNonNull(positions, "positions");
        if (session < sessionGeneration) return;
        if (session > sessionGeneration) {
            clear();
            sessionGeneration = session;
        } else if (revision <= revisions.getLong(dimensionKey)) {
            return;
        }
        if (positions.isEmpty()) {
            warnings.remove(dimensionKey);
            snapshotTicks.removeLong(dimensionKey);
        } else {
            warnings.put(dimensionKey, new LongOpenHashSet(positions));
            snapshotTicks.put(dimensionKey, ClientAnimationTicker.ticks());
        }
        revisions.put(dimensionKey, revision);
    }

    public void clear() {
        warnings.clear();
        revisions.clear();
        snapshotTicks.clear();
        sessionGeneration = Long.MIN_VALUE;
        icons.reset();
    }

    private boolean enabled() {
        if (CFNConfig.NODE.rendering.energyWarningIcons) return true;
        if (sessionGeneration != Long.MIN_VALUE) clear();
        return false;
    }

    public boolean hasWarningCandidates() {
        if (!enabled() || warnings.isEmpty()) return false;
        expireStaleSnapshots();
        return !warnings.isEmpty();
    }

    boolean hasWarning(String dimensionKey, long posLong) {
        if (!hasWarningCandidates()) return false;
        LongSet positions = warnings.get(dimensionKey);
        return positions != null && positions.contains(posLong);
    }

    void expireStaleSnapshots() {
        long tick = ClientAnimationTicker.ticks();
        for (var iterator = snapshotTicks.object2LongEntrySet().iterator(); iterator.hasNext(); ) {
            var entry = iterator.next();
            if (tick - entry.getLongValue() > SNAPSHOT_TTL_TICKS) {
                warnings.remove(entry.getKey());
                iterator.remove();
            }
        }
    }

    @SubscribeEvent
    public void onRenderWorldLast(RenderWorldLastEvent event) {
        if (!hasWarningCandidates()) return;
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.world == null || mc.player == null) return;
        LongSet positions = warnings.get("legacy:" + mc.player.dimension);
        if (positions == null) return;

        float partial = event.getPartialTicks();
        double cameraX = mc.player.lastTickPosX + (mc.player.posX - mc.player.lastTickPosX) * partial;
        double cameraY = mc.player.lastTickPosY + (mc.player.posY - mc.player.lastTickPosY) * partial;
        double cameraZ = mc.player.lastTickPosZ + (mc.player.posZ - mc.player.lastTickPosZ) * partial;
        // R_y(-yaw) R_x(pitch) S(-size, -size, size), shared by all camera-facing quads.
        double yaw = Math.toRadians(mc.getRenderManager().playerViewY);
        double pitch = Math.toRadians(mc.getRenderManager().playerViewX);
        float cosYaw = (float) Math.cos(yaw), sinYaw = (float) Math.sin(yaw);
        float sinPitch = (float) Math.sin(pitch), cosPitch = (float) Math.cos(pitch);
        icons.reset();
        for (var it = positions.iterator(); it.hasNext(); ) {
            BlockPos pos = BlockPos.fromLong(it.nextLong());
            double x = pos.getX() + 0.5D;
            double y = pos.getY() + ICON_HEIGHT;
            double z = pos.getZ() + 0.5D;
            double dx = x - mc.player.posX, dy = y - mc.player.posY, dz = z - mc.player.posZ;
            if (dx * dx + dy * dy + dz * dz > MAX_RENDER_DISTANCE_SQ) continue;
            icons.add(x - cameraX, y - cameraY, z - cameraZ,
                -ICON_SIZE * cosYaw, ICON_SIZE * sinYaw * sinPitch, 0,
                0, -ICON_SIZE * cosPitch, 0,
                -ICON_SIZE * sinYaw, -ICON_SIZE * cosYaw * sinPitch, 0, 1, 1, 1, 1);
        }
        if (icons.isEmpty()) return;
        ComponentAtlas atlas = ComponentAtlas.INSTANCE;
        atlas.awaitReady();
        AtlasRegion region = atlas.getRegion("warning");
        if (region != null) OverlayRenderer.drawIcons(icons, region);
    }
}
