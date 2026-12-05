package com.circulation.circulation_networks.utils;

import net.minecraft.client.Minecraft;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;

import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.player.LocalPlayer;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;
import org.lwjgl.system.MemoryUtil;
import java.nio.FloatBuffer;

import org.lwjgl.opengl.GL11;

@SuppressWarnings("unused")

@OnlyIn(Dist.CLIENT)

public final class RenderingUtils {

    private static final int CYLINDER_SIDES = 8;
    private static final double CYLINDER_ANGLE_STEP = 2.0 * Math.PI / CYLINDER_SIDES;

    private static int sphereVAO, sphereVBO, sphereVertexCount;
    private static boolean sphereVBOInitialized;
    private static int cachedSphereProgId;
    private static int locMV = -1, locProj = -1, locColor = -1;
    private static final FloatBuffer sphereMvBuf = MemoryUtil.memAllocFloat(16);
    private static final FloatBuffer sphereProjBuf = MemoryUtil.memAllocFloat(16);

    private RenderingUtils() {
    }

    public static void setupWorldRenderState() {

        RenderSystem.enableBlend();
        RenderSystem.disableDepthTest();
        RenderSystem.disableCull();
        RenderSystem.depthMask(false);

    }

    public static void restoreWorldRenderState() {

        RenderSystem.depthMask(true);
        RenderSystem.enableCull();
        RenderSystem.enableDepthTest();
        RenderSystem.defaultBlendFunc();
        RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);
        RenderSystem.disableBlend();

    }

    public static void setupAdditiveBlend() {

        RenderSystem.blendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE);

    }

    public static void seedModelViewFromPoseStack(PoseStack poseStack) {
        if (poseStack == null) {
            return;
        }

        RenderSystem.getModelViewStack().set(poseStack.last().pose());

        RenderSystem.applyModelViewMatrix();
    }

    public static void drawFilledBox(double x0, double y0, double z0,
                                     double x1, double y1, double z1,
                                     float r, float g, float b, float a) {

        Tesselator tess = Tesselator.getInstance();

        RenderSystem.setShaderColor(r, g, b, a);
        RenderSystem.setShader(GameRenderer::getPositionShader);
        BufferBuilder buf = tess.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION);

        buf.addVertex((float) x0, (float) y0, (float) z0);
        buf.addVertex((float) x1, (float) y0, (float) z0);
        buf.addVertex((float) x1, (float) y0, (float) z1);
        buf.addVertex((float) x0, (float) y0, (float) z1);
        buf.addVertex((float) x0, (float) y1, (float) z0);
        buf.addVertex((float) x0, (float) y1, (float) z1);
        buf.addVertex((float) x1, (float) y1, (float) z1);
        buf.addVertex((float) x1, (float) y1, (float) z0);
        buf.addVertex((float) x0, (float) y0, (float) z0);
        buf.addVertex((float) x0, (float) y1, (float) z0);
        buf.addVertex((float) x1, (float) y1, (float) z0);
        buf.addVertex((float) x1, (float) y0, (float) z0);
        buf.addVertex((float) x0, (float) y0, (float) z1);
        buf.addVertex((float) x1, (float) y0, (float) z1);
        buf.addVertex((float) x1, (float) y1, (float) z1);
        buf.addVertex((float) x0, (float) y1, (float) z1);
        buf.addVertex((float) x0, (float) y0, (float) z0);
        buf.addVertex((float) x0, (float) y0, (float) z1);
        buf.addVertex((float) x0, (float) y1, (float) z1);
        buf.addVertex((float) x0, (float) y1, (float) z0);
        buf.addVertex((float) x1, (float) y0, (float) z0);
        buf.addVertex((float) x1, (float) y1, (float) z0);
        buf.addVertex((float) x1, (float) y1, (float) z1);
        buf.addVertex((float) x1, (float) y0, (float) z1);
        BufferUploader.drawWithShader(buf.buildOrThrow());

    }

    public static void drawBoxEdges(double x0, double y0, double z0,
                                    double x1, double y1, double z1,
                                    float r, float g, float b, float a,
                                    float lineWidth) {

        Tesselator tess = Tesselator.getInstance();

        RenderSystem.setShaderColor(r, g, b, a);
        RenderSystem.lineWidth(lineWidth);
        RenderSystem.setShader(GameRenderer::getPositionShader);
        BufferBuilder buf = tess.begin(VertexFormat.Mode.DEBUG_LINES, DefaultVertexFormat.POSITION);

        buf.addVertex((float) x0, (float) y0, (float) z0);
        buf.addVertex((float) x1, (float) y0, (float) z0);
        buf.addVertex((float) x1, (float) y0, (float) z0);
        buf.addVertex((float) x1, (float) y0, (float) z1);
        buf.addVertex((float) x1, (float) y0, (float) z1);
        buf.addVertex((float) x0, (float) y0, (float) z1);
        buf.addVertex((float) x0, (float) y0, (float) z1);
        buf.addVertex((float) x0, (float) y0, (float) z0);
        buf.addVertex((float) x0, (float) y1, (float) z0);
        buf.addVertex((float) x1, (float) y1, (float) z0);
        buf.addVertex((float) x1, (float) y1, (float) z0);
        buf.addVertex((float) x1, (float) y1, (float) z1);
        buf.addVertex((float) x1, (float) y1, (float) z1);
        buf.addVertex((float) x0, (float) y1, (float) z1);
        buf.addVertex((float) x0, (float) y1, (float) z1);
        buf.addVertex((float) x0, (float) y1, (float) z0);
        buf.addVertex((float) x0, (float) y0, (float) z0);
        buf.addVertex((float) x0, (float) y1, (float) z0);
        buf.addVertex((float) x1, (float) y0, (float) z0);
        buf.addVertex((float) x1, (float) y1, (float) z0);
        buf.addVertex((float) x1, (float) y0, (float) z1);
        buf.addVertex((float) x1, (float) y1, (float) z1);
        buf.addVertex((float) x0, (float) y0, (float) z1);
        buf.addVertex((float) x0, (float) y1, (float) z1);
        BufferUploader.drawWithShader(buf.buildOrThrow());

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

        Tesselator tess = Tesselator.getInstance();

        RenderSystem.setShaderColor(r, g, b, alpha);
        RenderSystem.setShader(GameRenderer::getPositionShader);
        BufferBuilder buf = tess.begin(VertexFormat.Mode.TRIANGLE_STRIP, DefaultVertexFormat.POSITION);

        for (int i = 0; i <= CYLINDER_SIDES; i++) {
            double angle = CYLINDER_ANGLE_STEP * i;
            double cos = Math.cos(angle), sin = Math.sin(angle);
            double nx = radius * (cos * bx + sin * cx);
            double ny = radius * (cos * by + sin * cy);
            double nz = radius * (cos * bz + sin * cz);

            buf.addVertex((float)(fromX + nx), (float)(fromY + ny), (float)(fromZ + nz));
            buf.addVertex((float)(toX + nx), (float)(toY + ny), (float)(toZ + nz));

        }

        BufferUploader.drawWithShader(buf.buildOrThrow());

    }

    public static void drawSphere(float r, float g, float b, float radius, float alpha) {
        drawSphere(r, g, b, radius, alpha, 32, 32);
    }

    public static void drawSphere(float r, float g, float b, float radius, float alpha, int slices, int stacks) {

        drawSphereVBO(r, g, b, radius, alpha, slices, stacks);

    }

    private static FloatBuffer buildUnitSphereData(int slices, int stacks) {
        FloatBuffer buf = MemoryUtil.memAllocFloat(slices * stacks * 6 * 3);
        for (int i = 0; i < slices; i++) {
            double p1 = Math.PI * i / slices, p2 = Math.PI * (i + 1) / slices;
            for (int j = 0; j < stacks; j++) {
                double t1 = 2.0 * Math.PI * j / stacks, t2 = 2.0 * Math.PI * (j + 1) / stacks;
                float x00 = (float) (Math.sin(p1) * Math.cos(t1)), y00 = (float) Math.cos(p1), z00 = (float) (Math.sin(p1) * Math.sin(t1));
                float x10 = (float) (Math.sin(p2) * Math.cos(t1)), y10 = (float) Math.cos(p2), z10 = (float) (Math.sin(p2) * Math.sin(t1));
                float x01 = (float) (Math.sin(p1) * Math.cos(t2)), y01 = (float) Math.cos(p1), z01 = (float) (Math.sin(p1) * Math.sin(t2));
                float x11 = (float) (Math.sin(p2) * Math.cos(t2)), y11 = (float) Math.cos(p2), z11 = (float) (Math.sin(p2) * Math.sin(t2));
                buf.put(x00).put(y00).put(z00).put(x10).put(y10).put(z10).put(x01).put(y01).put(z01);
                buf.put(x10).put(y10).put(z10).put(x11).put(y11).put(z11).put(x01).put(y01).put(z01);
            }
        }
        buf.flip();
        return buf;
    }

    private static void ensureSphereVBO(int slices, int stacks) {
        if (sphereVBOInitialized) return;
        FloatBuffer data = buildUnitSphereData(slices, stacks);
        try {
            sphereVertexCount = data.remaining() / 3;
            sphereVBO = GlStateManager._glGenBuffers();
            sphereVAO = GL30.glGenVertexArrays();
            GlStateManager._glBindVertexArray(sphereVAO);
            GlStateManager._glBindBuffer(GL15.GL_ARRAY_BUFFER, sphereVBO);
            GL15.glBufferData(GL15.GL_ARRAY_BUFFER, data, GL15.GL_STATIC_DRAW);
            GL20.glVertexAttribPointer(0, 3, GL11.GL_FLOAT, false, 0, 0);
            GL20.glEnableVertexAttribArray(0);
            GlStateManager._glBindVertexArray(0);
            GlStateManager._glBindBuffer(GL15.GL_ARRAY_BUFFER, 0);
        } finally {
            MemoryUtil.memFree(data);
        }
        sphereVBOInitialized = true;
    }

    private static void drawSphereVBO(float r, float g, float b, float radius, float alpha, int slices, int stacks) {
        ensureSphereVBO(slices, stacks);
        int progId = GameRenderer.getPositionShader().getId();
        if (progId != cachedSphereProgId) {
            cachedSphereProgId = progId;
            locMV = GL20.glGetUniformLocation(progId, "ModelViewMat");
            locProj = GL20.glGetUniformLocation(progId, "ProjMat");
            locColor = GL20.glGetUniformLocation(progId, "ColorModulator");
        }

        org.joml.Matrix4fStack mvStack = RenderSystem.getModelViewStack();
        mvStack.pushMatrix();
        mvStack.scale(radius, radius, radius);
        sphereMvBuf.clear();
        mvStack.get(sphereMvBuf);
        sphereMvBuf.rewind();

        sphereProjBuf.clear();
        RenderSystem.getProjectionMatrix().get(sphereProjBuf);
        sphereProjBuf.rewind();

        GlStateManager._glUseProgram(progId);
        GL20.glUniformMatrix4fv(locMV, false, sphereMvBuf);
        GL20.glUniformMatrix4fv(locProj, false, sphereProjBuf);
        GL20.glUniform4f(locColor, r, g, b, alpha);

        GlStateManager._glBindVertexArray(sphereVAO);
        GL11.glDrawArrays(GL11.GL_TRIANGLES, 0, sphereVertexCount);
        GlStateManager._glBindVertexArray(0);

        GlStateManager._glUseProgram(0);

        mvStack.popMatrix();

    }

    public static double getPlayerRenderX(float partialTicks) {

        LocalPlayer p = Minecraft.getInstance().player;
        return p.xOld + (p.getX() - p.xOld) * partialTicks;

    }

    public static double getPlayerRenderY(float partialTicks) {

        LocalPlayer p = Minecraft.getInstance().player;
        return p.yOld + (p.getY() - p.yOld) * partialTicks;

    }

    public static double getPlayerRenderZ(float partialTicks) {

        LocalPlayer p = Minecraft.getInstance().player;
        return p.zOld + (p.getZ() - p.zOld) * partialTicks;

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

        RenderSystem.setShaderColor(r, g, b, 1.0f);
        RenderSystem.lineWidth(lineWidth);
        RenderSystem.setShader(GameRenderer::getPositionShader);
        Tesselator tess = Tesselator.getInstance();
        BufferBuilder buf = tess.begin(VertexFormat.Mode.DEBUG_LINES, DefaultVertexFormat.POSITION);
        for (int i = 0; i < verts.length; i += 3) {
            buf.addVertex(verts[i], verts[i + 1], verts[i + 2]);
        }
        BufferUploader.drawWithShader(buf.buildOrThrow());

        GL11.glDepthRange(0.0, 1.0);
    }

    public static void drawCachedIntersection(float[] verts, float r, float g, float b) {
        drawCachedIntersection(verts, r, g, b, 4.0f);
    }
}
