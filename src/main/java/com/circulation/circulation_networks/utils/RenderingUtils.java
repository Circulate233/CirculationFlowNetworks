package com.circulation.circulation_networks.utils;

import net.minecraft.client.Minecraft;

import net.minecraftforge.fml.relauncher.Side;
import net.minecraftforge.fml.relauncher.SideOnly;

import net.minecraft.client.entity.EntityPlayerSP;
import net.minecraft.client.renderer.BufferBuilder;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.renderer.Tessellator;
import net.minecraft.client.renderer.vertex.DefaultVertexFormats;

import org.lwjgl.opengl.GL11;

@SuppressWarnings("unused")

@SideOnly(Side.CLIENT)

public final class RenderingUtils {

    private static final int CYLINDER_SIDES = 8;
    private static final double CYLINDER_ANGLE_STEP = 2.0 * Math.PI / CYLINDER_SIDES;

    private RenderingUtils() {
    }

    public static void setupWorldRenderState() {

        GlStateManager.enableBlend();
        GlStateManager.disableDepth();
        GlStateManager.disableTexture2D();
        GlStateManager.disableLighting();
        GlStateManager.disableCull();
        GlStateManager.depthMask(false);

    }

    public static void restoreWorldRenderState() {

        GlStateManager.depthMask(true);
        GlStateManager.enableCull();
        GlStateManager.enableLighting();
        GlStateManager.enableTexture2D();
        GlStateManager.enableDepth();
        GlStateManager.blendFunc(GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA);
        GlStateManager.color(1.0F, 1.0F, 1.0F, 1.0F);
        GlStateManager.disableBlend();

    }

    public static void setupAdditiveBlend() {

        GlStateManager.blendFunc(GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE);

    }

    public static void drawFilledBox(double x0, double y0, double z0,
                                     double x1, double y1, double z1,
                                     float r, float g, float b, float a) {

        Tessellator tess = Tessellator.getInstance();
        BufferBuilder buf = tess.getBuffer();

        GlStateManager.color(r, g, b, a);
        buf.begin(GL11.GL_QUADS, DefaultVertexFormats.POSITION);

        buf.pos(x0, y0, z0).endVertex();
        buf.pos(x1, y0, z0).endVertex();
        buf.pos(x1, y0, z1).endVertex();
        buf.pos(x0, y0, z1).endVertex();
        buf.pos(x0, y1, z0).endVertex();
        buf.pos(x0, y1, z1).endVertex();
        buf.pos(x1, y1, z1).endVertex();
        buf.pos(x1, y1, z0).endVertex();
        buf.pos(x0, y0, z0).endVertex();
        buf.pos(x0, y1, z0).endVertex();
        buf.pos(x1, y1, z0).endVertex();
        buf.pos(x1, y0, z0).endVertex();
        buf.pos(x0, y0, z1).endVertex();
        buf.pos(x1, y0, z1).endVertex();
        buf.pos(x1, y1, z1).endVertex();
        buf.pos(x0, y1, z1).endVertex();
        buf.pos(x0, y0, z0).endVertex();
        buf.pos(x0, y0, z1).endVertex();
        buf.pos(x0, y1, z1).endVertex();
        buf.pos(x0, y1, z0).endVertex();
        buf.pos(x1, y0, z0).endVertex();
        buf.pos(x1, y1, z0).endVertex();
        buf.pos(x1, y1, z1).endVertex();
        buf.pos(x1, y0, z1).endVertex();
        tess.draw();

    }

    public static void drawBoxEdges(double x0, double y0, double z0,
                                    double x1, double y1, double z1,
                                    float r, float g, float b, float a,
                                    float lineWidth) {

        Tessellator tess = Tessellator.getInstance();
        BufferBuilder buf = tess.getBuffer();

        GlStateManager.color(r, g, b, a);
        GlStateManager.glLineWidth(lineWidth);
        buf.begin(GL11.GL_LINES, DefaultVertexFormats.POSITION);

        buf.pos(x0, y0, z0).endVertex();
        buf.pos(x1, y0, z0).endVertex();
        buf.pos(x1, y0, z0).endVertex();
        buf.pos(x1, y0, z1).endVertex();
        buf.pos(x1, y0, z1).endVertex();
        buf.pos(x0, y0, z1).endVertex();
        buf.pos(x0, y0, z1).endVertex();
        buf.pos(x0, y0, z0).endVertex();
        buf.pos(x0, y1, z0).endVertex();
        buf.pos(x1, y1, z0).endVertex();
        buf.pos(x1, y1, z0).endVertex();
        buf.pos(x1, y1, z1).endVertex();
        buf.pos(x1, y1, z1).endVertex();
        buf.pos(x0, y1, z1).endVertex();
        buf.pos(x0, y1, z1).endVertex();
        buf.pos(x0, y1, z0).endVertex();
        buf.pos(x0, y0, z0).endVertex();
        buf.pos(x0, y1, z0).endVertex();
        buf.pos(x1, y0, z0).endVertex();
        buf.pos(x1, y1, z0).endVertex();
        buf.pos(x1, y0, z1).endVertex();
        buf.pos(x1, y1, z1).endVertex();
        buf.pos(x0, y0, z1).endVertex();
        buf.pos(x0, y1, z1).endVertex();
        tess.draw();

    }

    public static void drawLaserCylinder(double fromX, double fromY, double fromZ,
                                         double toX, double toY, double toZ,
                                         float radius,
                                         float r, float g, float b, float alpha) {
        double dx = toX - fromX;
        double dy = toY - fromY;
        double dz = toZ - fromZ;
        double len = Math.sqrt(dx * dx + dy * dy + dz * dz);
        if (len < 1e-6) return;

        double ax = dx / len, ay = dy / len, az = dz / len;

        double bx, by, bz;
        if (Math.abs(ax) <= Math.abs(ay) && Math.abs(ax) <= Math.abs(az)) {
            bx = 0;
            by = -az;
            bz = ay;
        } else if (Math.abs(ay) <= Math.abs(az)) {
            bx = -az;
            by = 0;
            bz = ax;
        } else {
            bx = -ay;
            by = ax;
            bz = 0;
        }
        double bLen = Math.sqrt(bx * bx + by * by + bz * bz);
        bx /= bLen;
        by /= bLen;
        bz /= bLen;

        double cx = ay * bz - az * by;
        double cy = az * bx - ax * bz;
        double cz = ax * by - ay * bx;

        Tessellator tess = Tessellator.getInstance();
        BufferBuilder buf = tess.getBuffer();

        GlStateManager.color(r, g, b, alpha);
        buf.begin(GL11.GL_QUAD_STRIP, DefaultVertexFormats.POSITION);

        for (int i = 0; i <= CYLINDER_SIDES; i++) {
            double angle = CYLINDER_ANGLE_STEP * i;
            double cos = Math.cos(angle), sin = Math.sin(angle);
            double nx = radius * (cos * bx + sin * cx);
            double ny = radius * (cos * by + sin * cy);
            double nz = radius * (cos * bz + sin * cz);

            buf.pos(fromX + nx, fromY + ny, fromZ + nz).endVertex();
            buf.pos(toX + nx, toY + ny, toZ + nz).endVertex();

        }

        tess.draw();

    }

    public static void drawSphere(float r, float g, float b, float radius, float alpha) {
        drawSphere(r, g, b, radius, alpha, 32, 32);
    }

    public static void drawSphere(float r, float g, float b, float radius, float alpha, int slices, int stacks) {

        GlStateManager.color(r, g, b, alpha);
        Tessellator tess = Tessellator.getInstance();
        BufferBuilder buf = tess.getBuffer();
        buf.begin(GL11.GL_TRIANGLES, DefaultVertexFormats.POSITION_NORMAL);
        double phiStep = Math.PI / slices;
        double thetaStep = 2.0 * Math.PI / stacks;
        for (int i = 0; i < slices; i++) {
            double phi1 = phiStep * i;
            double phi2 = phiStep * (i + 1);
            double sinPhi1 = Math.sin(phi1), cosPhi1 = Math.cos(phi1);
            double sinPhi2 = Math.sin(phi2), cosPhi2 = Math.cos(phi2);
            for (int j = 0; j < stacks; j++) {
                double theta1 = thetaStep * j;
                double theta2 = thetaStep * (j + 1);
                double cosT1 = Math.cos(theta1), sinT1 = Math.sin(theta1);
                double cosT2 = Math.cos(theta2), sinT2 = Math.sin(theta2);
                float x00 = (float) (radius * sinPhi1 * cosT1);
                float y00 = (float) (radius * cosPhi1);
                float z00 = (float) (radius * sinPhi1 * sinT1);
                float x10 = (float) (radius * sinPhi2 * cosT1);
                float y10 = (float) (radius * cosPhi2);
                float z10 = (float) (radius * sinPhi2 * sinT1);
                float x01 = (float) (radius * sinPhi1 * cosT2);
                float y01 = (float) (radius * cosPhi1);
                float z01 = (float) (radius * sinPhi1 * sinT2);
                float x11 = (float) (radius * sinPhi2 * cosT2);
                float y11 = (float) (radius * cosPhi2);
                float z11 = (float) (radius * sinPhi2 * sinT2);
                buf.pos(x00, y00, z00).normal(x00 / radius, y00 / radius, z00 / radius).endVertex();
                buf.pos(x10, y10, z10).normal(x10 / radius, y10 / radius, z10 / radius).endVertex();
                buf.pos(x11, y11, z11).normal(x11 / radius, y11 / radius, z11 / radius).endVertex();
                buf.pos(x00, y00, z00).normal(x00 / radius, y00 / radius, z00 / radius).endVertex();
                buf.pos(x11, y11, z11).normal(x11 / radius, y11 / radius, z11 / radius).endVertex();
                buf.pos(x01, y01, z01).normal(x01 / radius, y01 / radius, z01 / radius).endVertex();
            }
        }
        tess.draw();

    }

    public static double getPlayerRenderX(float partialTicks) {

        EntityPlayerSP p = Minecraft.getMinecraft().player;
        return p.lastTickPosX + (p.posX - p.lastTickPosX) * partialTicks;

    }

    public static double getPlayerRenderY(float partialTicks) {

        EntityPlayerSP p = Minecraft.getMinecraft().player;
        return p.lastTickPosY + (p.posY - p.lastTickPosY) * partialTicks;

    }

    public static double getPlayerRenderZ(float partialTicks) {

        EntityPlayerSP p = Minecraft.getMinecraft().player;
        return p.lastTickPosZ + (p.posZ - p.lastTickPosZ) * partialTicks;

    }

    public static boolean isWithinRenderDistance(double posX, double posY, double posZ,
                                                 double playerX, double playerY, double playerZ,
                                                 double maxDistSq) {
        double dx = posX - playerX;
        double dy = posY - playerY;
        double dz = posZ - playerZ;
        return dx * dx + dy * dy + dz * dz <= maxDistSq;
    }

    public static void drawCachedIntersection(float[] verts, float r, float g, float b, float lineWidth) {
        if (verts.length == 0) return;
        GL11.glDepthRange(0.0, 0.9998);

        GlStateManager.color(r, g, b, 1.0f);
        GlStateManager.glLineWidth(lineWidth);
        Tessellator tess = Tessellator.getInstance();
        BufferBuilder buf = tess.getBuffer();
        buf.begin(GL11.GL_LINES, DefaultVertexFormats.POSITION);
        for (int i = 0; i < verts.length; i += 3) {
            buf.pos(verts[i], verts[i + 1], verts[i + 2]).endVertex();
        }
        tess.draw();

        GL11.glDepthRange(0.0, 1.0);
    }

    public static void drawCachedIntersection(float[] verts, float r, float g, float b) {
        drawCachedIntersection(verts, r, g, b, 4.0f);
    }
}
