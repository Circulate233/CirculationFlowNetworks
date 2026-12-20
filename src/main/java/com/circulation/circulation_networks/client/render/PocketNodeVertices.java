package com.circulation.circulation_networks.client.render;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import org.joml.Vector3f;

import java.util.ArrayList;

/** Bake a translucent model once, then append translated copies to the game's sorted vertex batch. */
final class PocketNodeVertices implements VertexConsumer {
    private static final class Vertex {
        float x, y, z, u, v, nx, ny, nz;
        int color = -1, overlay, light;
        final Vector3f position = new Vector3f();
        final Vector3f normal = new Vector3f();
    }

    private final ArrayList<Vertex> vertices = new ArrayList<>();
    private Vertex current;
    private int defaultColor = -1;
    private long preparedFrame = Long.MIN_VALUE;

    void prepare(long frame, PoseStack.Pose view) {
        if (preparedFrame == frame) return;
        for (int i = 0; i < vertices.size(); i++) {
            Vertex v = vertices.get(i);
            view.pose().transformDirection(v.x, v.y, v.z, v.position);
            view.normal().transform(v.nx, v.ny, v.nz, v.normal);
        }
        preparedFrame = frame;
    }

    @Override
    public VertexConsumer vertex(double x, double y, double z) {
        current = new Vertex();
        current.color = defaultColor;
        current.x = (float) x;
        current.y = (float) y;
        current.z = (float) z;
        vertices.add(current);
        return this;
    }

    @Override
    public VertexConsumer color(int r, int g, int b, int a) {
        return color(a << 24 | r << 16 | g << 8 | b);
    }

    @Override
    public VertexConsumer color(int color) {
        current.color = color;
        return this;
    }

    @Override
    public VertexConsumer uv(float u, float v) {
        current.u = u;
        current.v = v;
        return this;
    }

    @Override
    public VertexConsumer overlayCoords(int u, int v) {
        current.overlay = u | v << 16;
        return this;
    }

    @Override
    public VertexConsumer uv2(int u, int v) {
        current.light = u | v << 16;
        return this;
    }

    @Override
    public VertexConsumer normal(float x, float y, float z) {
        current.nx = x;
        current.ny = y;
        current.nz = z;
        return this;
    }

    @Override
    public void endVertex() {}

    @Override
    public void defaultColor(int r, int g, int b, int a) {
        defaultColor = a << 24 | r << 16 | g << 8 | b;
    }

    @Override
    public void unsetDefaultColor() {
        defaultColor = -1;
    }

    void emit(VertexConsumer out, float x, float y, float z) {
        for (int i = 0; i < vertices.size(); i++) {
            Vertex v = vertices.get(i);
            out.vertex(x + v.position.x, y + v.position.y, z + v.position.z,
                (v.color >> 16 & 255) / 255F, (v.color >> 8 & 255) / 255F, (v.color & 255) / 255F,
                (v.color >>> 24) / 255F, v.u, v.v, v.overlay, v.light, v.normal.x, v.normal.y, v.normal.z);
        }
    }
}
