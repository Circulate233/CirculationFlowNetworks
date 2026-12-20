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
import net.minecraft.core.BlockPos;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import org.joml.Matrix3f;

import java.util.Objects;

public final class EnergyWarningRenderingHandler {

    public static final EnergyWarningRenderingHandler INSTANCE = new EnergyWarningRenderingHandler();
    private static final long SNAPSHOT_TTL_TICKS = 200L;
    private static final double MAX_RENDER_DISTANCE_SQ = 48.0D * 48.0D;
    private static final float ICON_SIZE = 0.375F;
    private static final double ICON_HEIGHT = 1.25D;
    private final OverlayBatch icons = new OverlayBatch(OverlayBatch.Shape.ICON);
    private final Matrix3f billboard = new Matrix3f();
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
    public void onClientTick(ClientTickEvent.Pre event) {
        if (enabled() && !warnings.isEmpty()) expireStaleSnapshots();
    }

    @SubscribeEvent
    public void onRenderWorldLast(RenderLevelStageEvent.AfterTranslucentParticles event) {
        if (!hasWarningCandidates()) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.player == null) return;
        LongSet positions = warnings.get(mc.level.dimension().identifier().toString());
        if (positions == null) return;

        var camera = mc.gameRenderer.getMainCamera().position();
        double cameraX = camera.x;
        double cameraY = camera.y;
        double cameraZ = camera.z;
        billboard.rotation(mc.gameRenderer.getMainCamera().rotation()).scale(-ICON_SIZE, -ICON_SIZE, ICON_SIZE);
        icons.reset();
        for (var it = positions.iterator(); it.hasNext(); ) {
            long pos = it.nextLong();
            double x = BlockPos.getX(pos) + 0.5D;
            double y = BlockPos.getY(pos) + ICON_HEIGHT;
            double z = BlockPos.getZ(pos) + 0.5D;
            double dx = x - mc.player.getX(), dy = y - mc.player.getY(), dz = z - mc.player.getZ();
            if (dx * dx + dy * dy + dz * dz > MAX_RENDER_DISTANCE_SQ) continue;
            icons.add(x - cameraX, y - cameraY, z - cameraZ,
                billboard.m00(), billboard.m10(), 0, billboard.m01(), billboard.m11(), 0,
                billboard.m02(), billboard.m12(), 0, 1, 1, 1, 1);
        }
        if (icons.isEmpty()) return;
        ComponentAtlas atlas = ComponentAtlas.INSTANCE;
        atlas.awaitReady();
        AtlasRegion region = atlas.getRegion("warning");
        if (region != null) OverlayRenderer.drawIcons(event.getModelViewMatrix(), icons, region);
    }
}
