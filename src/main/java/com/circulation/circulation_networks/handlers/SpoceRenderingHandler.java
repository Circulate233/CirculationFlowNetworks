package com.circulation.circulation_networks.handlers;

import com.circulation.circulation_networks.api.API;
import com.circulation.circulation_networks.client.render.ClientAnimationTicker;
import com.circulation.circulation_networks.client.render.LegacyWorldRenderStateGuard;
import com.circulation.circulation_networks.items.CirculationConfiguratorModeModel.InspectionMode;
import com.circulation.circulation_networks.items.CirculationConfiguratorModeModel.ToolFunction;
import com.circulation.circulation_networks.items.CirculationConfiguratorState;
import com.circulation.circulation_networks.registry.CFNItems;
import com.circulation.circulation_networks.utils.AnimationUtils;
import com.circulation.circulation_networks.utils.RenderingUtils;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import net.minecraft.block.Block;
import net.minecraft.block.state.IBlockState;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityPlayerSP;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.EnumFacing;
import net.minecraft.util.math.AxisAlignedBB;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import net.minecraftforge.client.event.RenderWorldLastEvent;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
import net.minecraftforge.fml.common.gameevent.TickEvent;
import net.minecraftforge.fml.relauncher.Side;
import net.minecraftforge.fml.relauncher.SideOnly;
import org.lwjgl.opengl.GL11;

import java.util.Arrays;
import java.util.List;

@SideOnly(Side.CLIENT)
public class SpoceRenderingHandler {

    private static final int BUILD_BUF_SIZE = 1 << 17;
    private static final int RESCAN_INTERVAL = 3;
    private static final float[][] FILL = {{0, 0.4F, 0.8F}, {0.4F, 0.2F, 0.8F}, {0, 0.5F, 0.1F}};
    private static final float[][] WIRE = {{0.4F, 0.8F, 1}, {0.8F, 0.6F, 1}, {0.4F, 1, 0.4F}};
    public static SpoceRenderingHandler INSTANCE;

    private final ScopeBatch batch = new ScopeBatch();
    private BlockPos targetPos;
    private int targetDimensionId;
    private float lastAnimProgress, animProgress;

    // Allocated lazily, only when there is no usable sphere shader.
    private int displayLists;
    private float[] buildBuf;
    private final double[] angleScratch = new double[9];
    private final float[][] intersections = new float[3][];
    private int buildCount;
    private int tickCounter;

    private static float bright(float v) {
        return Math.min(1.0f, v * 1.3f);
    }

    private static int addCos(double[] buf, int count, double val) {
        if (val < -1.0 - 1E-9 || val > 1.0 + 1E-9) return count;
        val = val < -1.0 ? -1.0 : Math.min(val, 1.0);
        double a = Math.acos(val);
        buf[count++] = normalizeAngle(a);
        buf[count++] = normalizeAngle(-a);
        return count;
    }

    private static int addSin(double[] buf, int count, double val) {
        if (val < -1.0 - 1E-9 || val > 1.0 + 1E-9) return count;
        val = val < -1.0 ? -1.0 : Math.min(val, 1.0);
        double a = Math.asin(val);
        buf[count++] = normalizeAngle(a);
        buf[count++] = normalizeAngle(Math.PI - a);
        return count;
    }

    private static double normalizeAngle(double a) {
        a %= Math.PI * 2.0;
        return a < 0 ? a + Math.PI * 2.0 : a;
    }

    private static void sortAngles(double[] buf, int count) {
        for (int i = 1; i < count; i++) {
            double key = buf[i];
            int j = i - 1;
            while (j >= 0 && buf[j] > key) {
                buf[j + 1] = buf[j];
                j--;
            }
            buf[j + 1] = key;
        }
    }

    private static void vertex(ScopeMesh mesh, int id) {
        float[] p = mesh.positions;
        GL11.glVertex3f(p[id * 3], p[id * 3 + 1], p[id * 3 + 2]);
    }

    private void compileFallback() {
        ScopeMesh mesh = ScopeMesh.UNIT;
        displayLists = GL11.glGenLists(2);
        GL11.glNewList(displayLists, GL11.GL_COMPILE);
        GL11.glBegin(GL11.GL_TRIANGLES);
        for (short id : mesh.triangles) vertex(mesh, id);
        GL11.glEnd();
        GL11.glEndList();

        GL11.glNewList(displayLists + 1, GL11.GL_COMPILE);
        GL11.glBegin(GL11.GL_LINES);
        for (int i = 0; i < mesh.triangles.length; i++) {
            int a = mesh.triangles[i], b = mesh.triangles[i % 3 == 2 ? i - 2 : i + 1];
            // Adjacent triangles traverse each seam in opposite directions. Emit it once.
            if (a < b && mesh.distance[a] == 0 && mesh.distance[b] == 0) {
                vertex(mesh, a);
                vertex(mesh, b);
            }
        }
        GL11.glEnd();
        GL11.glEndList();
    }

    protected boolean drawInstanced(ScopeBatch scopes, int width, int height, float x, float y, float z) {
        return false;
    }

    private void drawFallback(World world, float rotation, boolean animating) {
        if (displayLists == 0) compileFallback();
        float width = GL11.glGetFloat(GL11.GL_LINE_WIDTH);
        try {
            for (int i = 0; i < batch.count; i++) {
                int kind = batch.kind(i);
                float radius = batch.uniforms[i * 4];
                float angle = rotation * batch.uniforms[i * 4 + 2];
                float[] fill = FILL[kind], wire = WIRE[kind];
                GlStateManager.blendFunc(GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA);
                GlStateManager.pushMatrix();
                try {
                    GlStateManager.rotate(angle, 0, 1, 0);
                    GlStateManager.rotate(angle * 0.5F, 1, 0, 0);
                    GlStateManager.scale(radius, radius, radius);
                    GlStateManager.color(fill[0], fill[1], fill[2], 0.2F);
                    GL11.glCallList(displayLists);
                    GlStateManager.color(wire[0], wire[1], wire[2], 0.8F);
                    GlStateManager.glLineWidth(2);
                    GL11.glCallList(displayLists + 1);
                } finally {
                    GlStateManager.popMatrix();
                }

                if (radius <= 0.1F) continue;
                GlStateManager.blendFunc(GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE);
                float[] lines = intersections[kind];
                if (animating || lines == null) {
                    lines = buildIntersectionGeometry(world, radius);
                    if (!animating) intersections[kind] = lines;
                }
                RenderingUtils.drawCachedIntersection(lines, bright(wire[0]), bright(wire[1]), bright(wire[2]));
            }
        } finally {
            GlStateManager.glLineWidth(width);
        }
    }

    public void setStaus(TileEntity te, double linkScope, double energyScope, double chargingScope) {
        if (te == null || te.getWorld() == null) {
            clear();
            return;
        }
        setStaus(te.getWorld().provider.getDimension(), te.getPos(), linkScope, energyScope, chargingScope);
    }

    public void setStaus(int dimensionId, BlockPos pos, double linkScope, double energyScope, double chargingScope) {
        this.targetDimensionId = dimensionId;
        this.targetPos = pos == null ? null : pos.toImmutable();
        batch.set((float) linkScope, (float) energyScope, (float) chargingScope);
        animProgress = lastAnimProgress = 0;
        Arrays.fill(intersections, null);
        tickCounter = 0;
    }

    private boolean isAnimating() {
        return animProgress < 1.0f;
    }

    private boolean isTargetStillPresent(World world) {
        if (world == null || targetPos == null) {
            return false;
        }
        return API.getNodeAt(world, targetPos) != null;
    }

    @SubscribeEvent
    public void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.START || targetPos == null) return;

        lastAnimProgress = animProgress;
        if (animProgress < 1.0f) {
            animProgress = AnimationUtils.advanceTowardsOne(animProgress, 0.025f);
        }

        if (!isAnimating()) {
            tickCounter++;
            if (tickCounter >= RESCAN_INTERVAL) {
                tickCounter = 0;
                Arrays.fill(intersections, null);
            }
        }
    }

    private float[] buildIntersectionGeometry(World world, double radius) {
        if (buildBuf == null) buildBuf = new float[BUILD_BUF_SIZE];
        buildCount = 0;
        int radInt = (int) Math.ceil(radius);
        double inner = Math.max(0.0, radius - 1.0);
        double outerSq = (radius + 1.0) * (radius + 1.0);
        double innerSq = inner * inner;
        BlockPos center = targetPos;

        double cx = center.getX() + 0.5;
        double cy = center.getY() + 0.5;
        double cz = center.getZ() + 0.5;

        List<AxisAlignedBB> boxes = new ObjectArrayList<>();
        for (int dx = -radInt; dx <= radInt; dx++) {
            double dx2 = (double) dx * dx;
            if (dx2 > outerSq) continue;
            for (int dy = -radInt; dy <= radInt; dy++) {
                double dy2 = (double) dy * dy;
                if (dx2 + dy2 > outerSq) continue;
                for (int dz = -radInt; dz <= radInt; dz++) {
                    double distSq = dx2 + dy2 + (double) dz * dz;
                    if (distSq > outerSq || distSq < innerSq) continue;

                    BlockPos worldBP = center.add(dx, dy, dz);
                    IBlockState state = world.getBlockState(worldBP);
                    if (state.getBlock().isAir(state, world, worldBP)) continue;

                    double mathCellMinX = dx - 0.5;
                    double mathCellMaxX = dx + 0.5;
                    double mathCellMinY = dy - 0.5;
                    double mathCellMaxY = dy + 0.5;
                    double mathCellMinZ = dz - 0.5;
                    double mathCellMaxZ = dz + 0.5;

                    boxes.clear();
                    state.addCollisionBoxToList(world, worldBP, new AxisAlignedBB(worldBP), boxes, null, false);

                    if (boxes.isEmpty()) {
                        AxisAlignedBB bb = state.getBoundingBox(world, worldBP);
                        if (bb != null && bb != Block.NULL_AABB) {
                            boxes.add(bb.offset(worldBP));
                        }
                    }

                    for (AxisAlignedBB bb : boxes) {
                        AxisAlignedBB mathBox = new AxisAlignedBB(
                            bb.minX - cx, bb.minY - cy, bb.minZ - cz,
                            bb.maxX - cx, bb.maxY - cy, bb.maxZ - cz
                        );

                        for (EnumFacing face : EnumFacing.VALUES) {
                            boolean isFlush = switch (face) {
                                case WEST -> Math.abs(mathBox.minX - mathCellMinX) < 1E-5;
                                case EAST -> Math.abs(mathBox.maxX - mathCellMaxX) < 1E-5;
                                case DOWN -> Math.abs(mathBox.minY - mathCellMinY) < 1E-5;
                                case UP -> Math.abs(mathBox.maxY - mathCellMaxY) < 1E-5;
                                case NORTH -> Math.abs(mathBox.minZ - mathCellMinZ) < 1E-5;
                                case SOUTH -> Math.abs(mathBox.maxZ - mathCellMaxZ) < 1E-5;
                            };

                            boolean shouldDraw = true;
                            if (isFlush) {
                                if (world.getBlockState(worldBP.offset(face)).isOpaqueCube()) {
                                    shouldDraw = false;
                                }
                            }

                            if (shouldDraw) {
                                appendAABBFace(face, mathBox, radius);
                            }
                        }
                    }
                }
            }
        }

        return Arrays.copyOf(buildBuf, buildCount);
    }

    private void appendAABBFace(EnumFacing face, AxisAlignedBB box, double R) {
        double planeW, minU, maxU, minV, maxV;
        switch (face) {
            case UP:
                planeW = box.maxY;
                minU = box.minX;
                maxU = box.maxX;
                minV = box.minZ;
                maxV = box.maxZ;
                break;
            case DOWN:
                planeW = box.minY;
                minU = box.minX;
                maxU = box.maxX;
                minV = box.minZ;
                maxV = box.maxZ;
                break;
            case SOUTH:
                planeW = box.maxZ;
                minU = box.minX;
                maxU = box.maxX;
                minV = box.minY;
                maxV = box.maxY;
                break;
            case NORTH:
                planeW = box.minZ;
                minU = box.minX;
                maxU = box.maxX;
                minV = box.minY;
                maxV = box.maxY;
                break;
            case EAST:
                planeW = box.maxX;
                minU = box.minZ;
                maxU = box.maxZ;
                minV = box.minY;
                maxV = box.maxY;
                break;
            case WEST:
                planeW = box.minX;
                minU = box.minZ;
                maxU = box.maxZ;
                minV = box.minY;
                maxV = box.maxY;
                break;
            default:
                return;
        }

        double r2 = R * R - planeW * planeW;
        if (r2 <= 1E-6) return;
        double r = Math.sqrt(r2);

        if (r < minU || -r > maxU || r < minV || -r > maxV) return;

        double offset = (face.getAxisDirection() == EnumFacing.AxisDirection.POSITIVE) ? 0.005 : -0.005;
        double rp = planeW + offset;

        int ac = 1;
        angleScratch[0] = 0.0;
        ac = addCos(angleScratch, ac, minU / r);
        ac = addCos(angleScratch, ac, maxU / r);
        ac = addSin(angleScratch, ac, minV / r);
        ac = addSin(angleScratch, ac, maxV / r);
        sortAngles(angleScratch, ac);

        final int SUB = 8;
        final double TWO_PI = Math.PI * 2.0;
        EnumFacing.Axis axis = face.getAxis();

        for (int i = 0; i < ac; i++) {
            double aStart = angleScratch[i];
            double aEnd = (i + 1 < ac) ? angleScratch[i + 1] : TWO_PI;
            if (aEnd - aStart < 1E-9) continue;

            double aMid = (aStart + aEnd) * 0.5;
            double uMid = r * Math.cos(aMid);
            double vMid = r * Math.sin(aMid);
            if (uMid < minU - 1E-6 || uMid > maxU + 1E-6 || vMid < minV - 1E-6 || vMid > maxV + 1E-6) continue;

            double span = aEnd - aStart;
            for (int j = 0; j < SUB; j++) {
                double a1 = aStart + span * j / SUB;
                double a2 = aStart + span * (j + 1) / SUB;
                double u1 = r * Math.cos(a1), v1 = r * Math.sin(a1);
                double u2 = r * Math.cos(a2), v2 = r * Math.sin(a2);
                if (buildCount + 6 > buildBuf.length) return;

                if (axis == EnumFacing.Axis.Y) {
                    buildBuf[buildCount++] = (float) u1;
                    buildBuf[buildCount++] = (float) rp;
                    buildBuf[buildCount++] = (float) v1;
                    buildBuf[buildCount++] = (float) u2;
                    buildBuf[buildCount++] = (float) rp;
                    buildBuf[buildCount++] = (float) v2;
                } else if (axis == EnumFacing.Axis.Z) {
                    buildBuf[buildCount++] = (float) u1;
                    buildBuf[buildCount++] = (float) v1;
                    buildBuf[buildCount++] = (float) rp;
                    buildBuf[buildCount++] = (float) u2;
                    buildBuf[buildCount++] = (float) v2;
                    buildBuf[buildCount++] = (float) rp;
                } else {
                    buildBuf[buildCount++] = (float) rp;
                    buildBuf[buildCount++] = (float) v1;
                    buildBuf[buildCount++] = (float) u1;
                    buildBuf[buildCount++] = (float) rp;
                    buildBuf[buildCount++] = (float) v2;
                    buildBuf[buildCount++] = (float) u2;
                }
            }
        }
    }

    public void clear() {
        targetPos = null;
        animProgress = lastAnimProgress = 0;
        Arrays.fill(intersections, null);
        releaseResources();
    }

    public void releaseResources() {
        if (displayLists != 0) GL11.glDeleteLists(displayLists, 2);
        displayLists = 0;
        buildBuf = null;
    }

    @SubscribeEvent
    public void onRenderWorldLast(RenderWorldLastEvent event) {
        if (targetPos == null || batch.count == 0) return;
        Minecraft mc = Minecraft.getMinecraft();
        EntityPlayerSP p = mc.player;
        BlockPos pos = targetPos;
        if (p == null || mc.world == null || p.dimension != targetDimensionId || pos.distanceSq(p.posX, p.posY, p.posZ) > 2500) {
            clear();
            return;
        }
        if (!isTargetStillPresent(mc.world)) {
            clear();
            return;
        }

        var stack = p.getHeldItemMainhand();
        if (!(stack.getItem() == CFNItems.circulationConfigurator
            && CirculationConfiguratorState.getFunction(stack) == ToolFunction.INSPECTION
            && InspectionMode.fromID(CirculationConfiguratorState.getSubMode(stack)).isMode(InspectionMode.SPOCE)))
            return;

        float partial = event.getPartialTicks();
        double renderPosX = p.lastTickPosX + (p.posX - p.lastTickPosX) * partial;
        double renderPosY = p.lastTickPosY + (p.posY - p.lastTickPosY) * partial;
        double renderPosZ = p.lastTickPosZ + (p.posZ - p.lastTickPosZ) * partial;

        double tx = pos.getX() + 0.5 - renderPosX;
        double ty = pos.getY() + 0.5 - renderPosY;
        double tz = pos.getZ() + 0.5 - renderPosZ;

        float interpFactor = AnimationUtils.easeOutCubic(lastAnimProgress + (animProgress - lastAnimProgress) * partial);
        float angle = (ClientAnimationTicker.ticks() % 900 + partial) * 0.8F;
        if (!batch.prepare(interpFactor, angle) || mc.displayWidth <= 0 || mc.displayHeight <= 0) return;

        if (drawInstanced(batch, mc.displayWidth, mc.displayHeight, (float) tx, (float) ty, (float) tz)) return;
        try (var ignored = LegacyWorldRenderStateGuard.openHudPass("node ranges")) {
            GlStateManager.translate(tx, ty, tz);
            GlStateManager.disableTexture2D();
            GlStateManager.enableDepth();
            drawFallback(mc.world, angle, isAnimating() || lastAnimProgress < 1.0F);
        }
    }
}
