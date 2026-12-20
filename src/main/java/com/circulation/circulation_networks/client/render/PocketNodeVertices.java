package com.circulation.circulation_networks.client.render;

import com.mojang.blaze3d.vertex.VertexConsumer;

import java.util.ArrayList;

/** Bake a translucent model once, then append translated copies to the game's sorted vertex batch. */
final class PocketNodeVertices implements VertexConsumer {
    private static final class Vertex {
        float x, y, z, u, v, nx, ny, nz;
        int color = -1, overlay, light;
    }

    private final ArrayList<Vertex> vertices = new ArrayList<>();
    private Vertex current;

    @Override
    public VertexConsumer addVertex(float x, float y, float z) {
        current = new Vertex();
        current.x = x;
        current.y = y;
        current.z = z;
        vertices.add(current);
        return this;
    }

    @Override
    public VertexConsumer setColor(int r, int g, int b, int a) {
        return setColor(a << 24 | r << 16 | g << 8 | b);
    }

    @Override
    public VertexConsumer setColor(int color) {
        current.color = color;
        return this;
    }

    @Override
    public VertexConsumer setUv(float u, float v) {
        current.u = u;
        current.v = v;
        return this;
    }

    @Override
    public VertexConsumer setUv1(int u, int v) {
        current.overlay = u | v << 16;
        return this;
    }

    @Override
    public VertexConsumer setUv2(int u, int v) {
        current.light = u | v << 16;
        return this;
    }

    @Override
    public VertexConsumer setNormal(float x, float y, float z) {
        current.nx = x;
        current.ny = y;
        current.nz = z;
        return this;
    }

    @Override
    public VertexConsumer setLineWidth(float width) {
        return this; // Entity quads have no line width.
    }

    @Override
    public VertexConsumer setUv3(float u, float v) {
        return this; // Attached hosts have no glint pass.
    }

    void emit(VertexConsumer out, float x, float y, float z) {
        for (int i = 0; i < vertices.size(); i++) {
            Vertex v = vertices.get(i);
            out.addVertex(x + v.x, y + v.y, z + v.z, v.color, v.u, v.v, v.overlay, v.light, v.nx, v.ny, v.nz);
        }
    }
}
