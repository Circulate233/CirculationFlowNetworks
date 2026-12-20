package com.circulation.circulation_networks.handlers;

import com.circulation.circulation_networks.client.render.OverlayBatch;
import com.circulation.circulation_networks.client.render.OverlayRenderer;
import com.circulation.circulation_networks.items.CirculationConfiguratorModeModel.InspectionMode;
import com.circulation.circulation_networks.items.CirculationConfiguratorModeModel.ToolFunction;
import com.circulation.circulation_networks.items.CirculationConfiguratorState;
import com.circulation.circulation_networks.math.Vec3d;
import com.circulation.circulation_networks.registry.CFNItems;
import com.google.common.collect.HashMultiset;
import com.google.common.collect.Multiset;
import it.unimi.dsi.fastutil.objects.ObjectLinkedOpenHashSet;
import it.unimi.dsi.fastutil.objects.ObjectSet;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import net.minecraftforge.client.event.RenderLevelStageEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;

@OnlyIn(Dist.CLIENT)
public final class NodeNetworkRenderingHandler {

    public static final NodeNetworkRenderingHandler INSTANCE = new NodeNetworkRenderingHandler();

    private static final float CORE_RADIUS = 0.04f;
    private static final float GLOW_RADIUS = 0.10f;
    private static final double MAX_RENDER_DISTANCE = 128.0D;
    private static final double MAX_RENDER_DISTANCE_SQ = MAX_RENDER_DISTANCE * MAX_RENDER_DISTANCE;

    private static final float SPHERE_CORE_RADIUS = 0.12f;
    private static final float SPHERE_GLOW_RADIUS = 0.28f;
    private final OverlayBatch beams = new OverlayBatch(OverlayBatch.Shape.CYLINDER);
    private final OverlayBatch endpoints = new OverlayBatch(OverlayBatch.Shape.SPHERE);
    private final ObjectSet<Line> nodeLinks = new ObjectLinkedOpenHashSet<>();
    private final ObjectSet<Line> machineLinks = new ObjectLinkedOpenHashSet<>();
    private final Multiset<Pos> nodePoss = HashMultiset.create();
    private final Multiset<Pos> machinePoss = HashMultiset.create();

    private static double distanceSqToPoint(double x, double y, double z, Pos pos) {
        double dx = pos.x - x;
        double dy = pos.y - y;
        double dz = pos.z - z;
        return dx * dx + dy * dy + dz * dz;
    }

    private static double distanceSqToSegment(double x, double y, double z, Line line) {
        double abX = line.to.x - line.from.x;
        double abY = line.to.y - line.from.y;
        double abZ = line.to.z - line.from.z;
        double apX = x - line.from.x;
        double apY = y - line.from.y;
        double apZ = z - line.from.z;
        double abLengthSq = abX * abX + abY * abY + abZ * abZ;
        if (abLengthSq <= 1.0E-6D) {
            return distanceSqToPoint(x, y, z, line.from);
        }
        double t = (apX * abX + apY * abY + apZ * abZ) / abLengthSq;
        t = Math.max(0.0D, Math.min(1.0D, t));
        double closestX = line.from.x + abX * t;
        double closestY = line.from.y + abY * t;
        double closestZ = line.from.z + abZ * t;
        double dx = closestX - x;
        double dy = closestY - y;
        double dz = closestZ - z;
        return dx * dx + dy * dy + dz * dz;
    }

    private static boolean canLineReachRenderDistance(double x, double y, double z, Line line) {
        double dx = line.centerX - x;
        double dy = line.centerY - y;
        double dz = line.centerZ - z;
        return dx * dx + dy * dy + dz * dz <= line.maxReachSq;
    }

    public void addNodeLink(long a, long b) {
        var l = Line.create(a, b);
        if (nodeLinks.add(l)) {
            nodePoss.add(l.from);
            nodePoss.add(l.to);
        }
    }

    public void addMachineLink(long a, long b) {
        var l = Line.create(a, b);
        if (machineLinks.add(l)) {
            machinePoss.add(l.from);
            machinePoss.add(l.to);
        }
    }

    public void removeNodeLink(long a, long b) {
        var l = Line.create(a, b);
        if (nodeLinks.remove(l)) {
            nodePoss.remove(l.from);
            nodePoss.remove(l.to);
        }
    }

    public void removeMachineLink(long a, long b) {
        var l = Line.create(a, b);
        if (machineLinks.remove(l)) {
            machinePoss.remove(l.from);
            machinePoss.remove(l.to);
        }
    }

    public void clearLinks() {
        nodeLinks.clear();
        machineLinks.clear();
        nodePoss.clear();
        machinePoss.clear();
    }

    @SubscribeEvent
    public void renderWorldLastEvent(RenderLevelStageEvent event) {
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_TRANSLUCENT_BLOCKS) return;
        if (nodeLinks.isEmpty() && machineLinks.isEmpty()) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) return;
        var stack = mc.player.getMainHandItem();
        if (stack.getItem() != CFNItems.circulationConfigurator
            || CirculationConfiguratorState.getFunction(stack) != ToolFunction.INSPECTION) return;
        InspectionMode mode = InspectionMode.fromID(CirculationConfiguratorState.getSubMode(stack));
        if (!mode.isLinkMode()) return;
        boolean showNodes = mode.showNodeLinks();
        boolean showMachines = mode.showMachineLinks();

        var camera = event.getCamera().getPosition();
        double cameraX = camera.x;
        double cameraY = camera.y;
        double cameraZ = camera.z;
        beams.reset();
        endpoints.reset();
        if (showNodes) {
            addLinks(nodeLinks, cameraX, cameraY, cameraZ, 0.3F, 1.0F);
            for (var pos : nodePoss.elementSet()) {
                float red = showMachines && machinePoss.contains(pos) ? 1.0F : 0.0F;
                addEndpoint(pos, cameraX, cameraY, cameraZ, red, 1.0F);
            }
        }
        if (showMachines) {
            addLinks(machineLinks, cameraX, cameraY, cameraZ, 1.0F, 0.3F);
            for (var pos : machinePoss.elementSet()) {
                if (showNodes && nodePoss.contains(pos)) continue;
                addEndpoint(pos, cameraX, cameraY, cameraZ, 1.0F, 0.0F);
            }
        }
        OverlayRenderer.drawOverlay(event.getPoseStack().last().pose(), beams, endpoints);
    }

    private void addLinks(ObjectSet<Line> links, double x, double y, double z, float red, float blue) {
        for (Line link : links) {
            if (!canLineReachRenderDistance(x, y, z, link)
                || distanceSqToSegment(x, y, z, link) > MAX_RENDER_DISTANCE_SQ) continue;
            beams.addLink(link.from.x - x, link.from.y - y, link.from.z - z,
                link.to.x - link.from.x, link.to.y - link.from.y, link.to.z - link.from.z,
                GLOW_RADIUS, CORE_RADIUS, red, 0.3F, blue);
        }
    }

    private void addEndpoint(Pos pos, double x, double y, double z, float red, float blue) {
        if (distanceSqToPoint(x, y, z, pos) > MAX_RENDER_DISTANCE_SQ) return;
        endpoints.addScaled(pos.x - x, pos.y - y, pos.z - z, SPHERE_GLOW_RADIUS, red, 0, blue, 0.3F);
        endpoints.addScaled(pos.x - x, pos.y - y, pos.z - z, SPHERE_CORE_RADIUS, red, 0, blue, 0.9F);
    }

    private record Line(Pos from, Pos to, int hash, double centerX, double centerY, double centerZ, double maxReachSq) {

        private static Line create(long from, long to) {
            var fromP = Pos.fromLong(from);
            var toP = Pos.fromLong(to);
            int h1 = fromP.hashCode();
            int h2 = toP.hashCode();
            int mixedHash = (h1 < h2) ? (31 * h1 + h2) : (31 * h2 + h1);
            double centerX = (fromP.x + toP.x) * 0.5D;
            double centerY = (fromP.y + toP.y) * 0.5D;
            double centerZ = (fromP.z + toP.z) * 0.5D;
            double dx = toP.x - fromP.x;
            double dy = toP.y - fromP.y;
            double dz = toP.z - fromP.z;
            double halfLength = Math.sqrt(dx * dx + dy * dy + dz * dz) * 0.5D;
            double maxReach = MAX_RENDER_DISTANCE + halfLength;
            return new Line(fromP, toP, mixedHash, centerX, centerY, centerZ, maxReach * maxReach);
        }

        @Override
        public boolean equals(Object o) {
            if (o == null || getClass() != o.getClass()) return false;
            Line line = (Line) o;
            if (this.hash != line.hash) return false;
            return (from.equals(line.from) && to.equals(line.to)) || (from.equals(line.to) && to.equals(line.from));
        }

        @Override
        public int hashCode() {
            return hash;
        }
    }

    private static class Pos extends Vec3d {

        private final int hash;

        public Pos(int xIn, int yIn, int zIn) {
            this(xIn + 0.5, yIn + 0.5, zIn + 0.5);
        }

        public Pos(double xIn, double yIn, double zIn) {
            super(xIn, yIn, zIn);
            hash = super.hashCode();
        }

        public static Pos fromLong(long serialized) {
            return new Pos(BlockPos.getX(serialized), BlockPos.getY(serialized), BlockPos.getZ(serialized));
        }

        @Override
        public int hashCode() {
            return hash;
        }

        @Override
        public boolean equals(Object o) {
            if (o == null || getClass() != o.getClass()) return false;
            var pos = (Pos) o;
            return this.x == pos.x && this.y == pos.y && this.z == pos.z;
        }
    }
}
