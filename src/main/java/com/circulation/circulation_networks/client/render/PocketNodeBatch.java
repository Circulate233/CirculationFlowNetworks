package com.circulation.circulation_networks.client.render;

import com.mojang.blaze3d.vertex.PoseStack;
import it.unimi.dsi.fastutil.floats.FloatArrayList;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.Direction;
import net.minecraft.util.LightCoordsUtil;
import org.joml.Matrix3f;

import java.util.IdentityHashMap;
import java.util.List;

/** One collection per world submission. GUI item renders never join this batch. */
public final class PocketNodeBatch {
    private static final IdentityHashMap<List<BakedQuad>, Template[]> TEMPLATES = new IdentityHashMap<>();
    private static PocketNodeBatch current;
    private final IdentityHashMap<Template, FloatArrayList> translations = new IdentityHashMap<>();
    private final Matrix3f basis = new Matrix3f();
    private final SubmitNodeCollector collector;
    private int face;

    public PocketNodeBatch(SubmitNodeCollector collector) {
        this.collector = collector;
    }

    public void submit(ItemStackRenderState state, PoseStack stack, Direction face) {
        var previous = current;
        current = this;
        this.face = (face == null ? Direction.UP : face).ordinal();
        try {
            state.submit(stack, collector, LightCoordsUtil.FULL_BRIGHT, OverlayTexture.NO_OVERLAY, 0);
        } finally {
            current = previous;
        }
    }

    static boolean collect(SubmitNodeCollector collector, PoseStack stack, NodeGeometry model,
                           RenderType cutout, RenderType translucent, int light) {
        var batch = current;
        if (batch == null || batch.collector != collector) return false;
        if (!model.cutout.isEmpty() && !NodeInstanceBatch.add(collector, cutout, model, stack.last(), light)) {
            batch.append(stack, model.cutout, cutout, light);
        }
        if (!model.translucent.isEmpty()) batch.append(stack, model.translucent, translucent, light);
        return true;
    }

    private void append(PoseStack stack, List<BakedQuad> quads, RenderType type, int light) {
        var slots = TEMPLATES.computeIfAbsent(quads, ignored -> new Template[Direction.values().length]);
        var pose = stack.last();
        var matrix = pose.pose();
        var template = slots[face];
        // Rebuild if a resource pack supplies a dynamic transform for this item.
        if (template == null || template.light != light || !template.basis.equals(basis.set(matrix))
            || !template.normal.equals(pose.normal())) {
            var local = pose.copy();
            local.pose().setTranslation(0, 0, 0);
            var vertices = new PocketNodeVertices();
            NodeGeometry.emit(quads, local, vertices, light);
            template = new Template(new Matrix3f(matrix), new Matrix3f(pose.normal()), light, vertices);
            slots[face] = template;
        }
        FloatArrayList offsets = translations.get(template);
        if (offsets == null) {
            var positions = new FloatArrayList();
            var vertices = template.vertices;
            translations.put(template, positions);
            // The collector consumes this frame-owned list after the submission window closes.
            collector.submitCustomGeometry(stack, type, (ignored, out) -> {
                float[] xyz = positions.elements();
                for (int i = 0; i < positions.size(); i += 3) {
                    vertices.emit(out, xyz[i], xyz[i + 1], xyz[i + 2]);
                }
            });
            offsets = positions;
        }
        offsets.add(matrix.m30());
        offsets.add(matrix.m31());
        offsets.add(matrix.m32());
    }

    static void clear() {
        TEMPLATES.clear();
    }

    private record Template(Matrix3f basis, Matrix3f normal, int light, PocketNodeVertices vertices) {}
}
