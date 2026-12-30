package com.circulation.circulation_networks.handlers;

import com.circulation.circulation_networks.utils.ShaderHelper;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.fml.relauncher.Side;
import net.minecraftforge.fml.relauncher.SideOnly;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL31;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;

@SideOnly(Side.CLIENT)
public class SpoceRenderingHandlerGL32L2 extends SpoceRenderingHandler {

    private static final ResourceLocation SHADER_VERT = new ResourceLocation("circulation_networks", "shaders/sphere_depth.vsh");
    private static final ResourceLocation SHADER_FRAG = new ResourceLocation("circulation_networks", "shaders/sphere_depth.fsh");
    private final FloatBuffer projection = BufferUtils.createFloatBuffer(16);
    private final FloatBuffer view = BufferUtils.createFloatBuffer(16);
    private final FloatBuffer params = BufferUtils.createFloatBuffer(16);
    private final ScopeDepthBounds bounds = new ScopeDepthBounds();
    private int vao, vertices, indices;
    private int program, depthTexture, depthWidth, depthHeight;
    private int projectionLocation, viewLocation, scopesLocation, depthScaleLocation, depthSamplerLocation;
    private boolean initialized;

    protected int upload(int target, ByteBuffer data) {
        int buffer = GL15.glGenBuffers();
        GL15.glBindBuffer(target, buffer);
        GL15.glBufferData(target, data, GL15.GL_STATIC_DRAW);
        return buffer;
    }

    protected void setMatrix(int location, FloatBuffer data) {
        GL20.glUniformMatrix4(location, false, data);
    }

    protected int loadProgram() {
        return ShaderHelper.loadShader(SHADER_VERT, SHADER_FRAG, "inPosition", "Color");
    }

    private void initialize() {
        program = loadProgram();
        if (program == 0) return;
        projectionLocation = GL20.glGetUniformLocation(program, "u_ProjectionMatrix");
        viewLocation = GL20.glGetUniformLocation(program, "u_ModelViewMatrix");
        scopesLocation = GL20.glGetUniformLocation(program, "Scopes");
        depthScaleLocation = GL20.glGetUniformLocation(program, "u_DepthScale");
        depthSamplerLocation = GL20.glGetUniformLocation(program, "u_DepthTexture");
        if (scopesLocation < 0 || depthSamplerLocation < 0 || depthScaleLocation < 0) {
            // An incompatible resource pack can still link the old single-sphere program.
            ShaderHelper.deleteProgram(program);
            program = 0;
            return;
        }
        depthTexture = GL11.glGenTextures();
        vao = GL30.glGenVertexArrays();
        GL30.glBindVertexArray(vao);
        vertices = upload(GL15.GL_ARRAY_BUFFER, ScopeMesh.UNIT.vertices());
        GL20.glVertexAttribPointer(0, 3, GL11.GL_FLOAT, false, ScopeMesh.STRIDE, 0L);
        GL20.glVertexAttribPointer(1, 4, GL11.GL_UNSIGNED_BYTE, true, ScopeMesh.STRIDE, 12L);
        GL20.glEnableVertexAttribArray(0);
        GL20.glEnableVertexAttribArray(1);
        indices = upload(GL15.GL_ELEMENT_ARRAY_BUFFER, ScopeMesh.UNIT.indices());
    }

    @Override
    protected boolean drawInstanced(ScopeBatch scopes, int width, int height, float x, float y, float z) {
        // Read through Minecraft's matrix API so compatibility renderers can supply emulated matrices.
        projection.clear();
        view.clear();
        GlStateManager.getFloat(GL11.GL_PROJECTION_MATRIX, projection);
        GlStateManager.getFloat(GL11.GL_MODELVIEW_MATRIX, view);
        for (int i = 0; i < 4; i++) {
            view.put(12 + i, view.get(i) * x + view.get(4 + i) * y + view.get(8 + i) * z + view.get(12 + i));
        }
        float radius = 0;
        for (int i = 0; i < scopes.count; i++) radius = Math.max(radius, scopes.uniforms[4 * i]);
        params.clear();
        GlStateManager.getFloat(GL11.GL_VIEWPORT, params);
        if (!bounds.project(projection, view, radius, (int) params.get(2), (int) params.get(3))) return true;
        int left = Math.max(0, (int) params.get(0) + bounds.x);
        int bottom = Math.max(0, (int) params.get(1) + bounds.y);
        int right = Math.min(width, (int) params.get(0) + bounds.x + bounds.width);
        int top = Math.min(height, (int) params.get(1) + bounds.y + bounds.height);
        if (right <= left || top <= bottom) return true;

        int previousVao = GL11.glGetInteger(GL30.GL_VERTEX_ARRAY_BINDING);
        if (!initialized) {
            int previousBuffer = GL11.glGetInteger(GL15.GL_ARRAY_BUFFER_BINDING);
            try {
                initialize();
                initialized = true;
            } finally {
                GL30.glBindVertexArray(previousVao);
                GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, previousBuffer);
            }
        }
        if (program == 0) return false;

        // Only the fixed-function fallback needs the full world guard. Keep the matrix stacks,
        // client arrays and Minecraft's cached fixed-function state untouched on the shader path.
        int previousProgram = GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM);
        int active = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
        boolean blend = GL11.glIsEnabled(GL11.GL_BLEND);
        boolean depth = GL11.glIsEnabled(GL11.GL_DEPTH_TEST);
        boolean depthMask = GL11.glGetBoolean(GL11.GL_DEPTH_WRITEMASK);
        int depthFunc = GL11.glGetInteger(GL11.GL_DEPTH_FUNC);
        boolean cull = GL11.glIsEnabled(GL11.GL_CULL_FACE);
        int srcRgb = GL11.glGetInteger(GL14.GL_BLEND_SRC_RGB);
        int dstRgb = GL11.glGetInteger(GL14.GL_BLEND_DST_RGB);
        int srcAlpha = GL11.glGetInteger(GL14.GL_BLEND_SRC_ALPHA);
        int dstAlpha = GL11.glGetInteger(GL14.GL_BLEND_DST_ALPHA);
        int rgbEquation = GL11.glGetInteger(GL20.GL_BLEND_EQUATION_RGB);
        int alphaEquation = GL11.glGetInteger(GL20.GL_BLEND_EQUATION_ALPHA);
        GL13.glActiveTexture(GL13.GL_TEXTURE2);
        int previousTexture = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        try {
            captureDepth(width, height, left, bottom, right - left, top - bottom);
            GL11.glEnable(GL11.GL_BLEND);
            GL14.glBlendEquation(GL14.GL_FUNC_ADD);
            GL11.glBlendFunc(GL11.GL_ONE, GL11.GL_ONE_MINUS_SRC_ALPHA);
            GL11.glEnable(GL11.GL_DEPTH_TEST);
            GL11.glDepthFunc(GL11.GL_LEQUAL);
            GL11.glDepthMask(false);
            GL11.glDisable(GL11.GL_CULL_FACE);
            GL20.glUseProgram(program);
            GL30.glBindVertexArray(vao);
            setMatrix(projectionLocation, projection);
            setMatrix(viewLocation, view);
            // Convert the 0.04-block contour width to window depth using the projection derivative.
            GL20.glUniform1f(depthScaleLocation, Math.abs(projection.get(14)) * 0.02F);
            params.clear();
            params.put(scopes.uniforms).flip();
            setMatrix(scopesLocation, params);
            GL20.glUniform1i(depthSamplerLocation, 2);
            GL31.glDrawElementsInstanced(GL11.GL_TRIANGLES, ScopeMesh.INDEX_COUNT, GL11.GL_UNSIGNED_SHORT, 0L, scopes.count);
            return true;
        } finally {
            GL30.glBindVertexArray(previousVao);
            GL20.glUseProgram(previousProgram);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, previousTexture);
            GL13.glActiveTexture(active);
            GL14.glBlendFuncSeparate(srcRgb, dstRgb, srcAlpha, dstAlpha);
            GL20.glBlendEquationSeparate(rgbEquation, alphaEquation);
            if (!blend) GL11.glDisable(GL11.GL_BLEND);
            if (cull) GL11.glEnable(GL11.GL_CULL_FACE);
            GL11.glDepthMask(depthMask);
            GL11.glDepthFunc(depthFunc);
            if (!depth) GL11.glDisable(GL11.GL_DEPTH_TEST);
        }
    }

    private void captureDepth(int width, int height, int x, int y, int copyWidth, int copyHeight) {
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, depthTexture);
        if (width != depthWidth || height != depthHeight) {
            GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL30.GL_DEPTH_COMPONENT32F, width, height, 0,
                GL11.GL_DEPTH_COMPONENT, GL11.GL_FLOAT, (ByteBuffer) null);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
            depthWidth = width;
            depthHeight = height;
        }
        int draw = GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING);
        int read = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
        try {
            if (read != draw) GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, draw);
            GL11.glCopyTexSubImage2D(GL11.GL_TEXTURE_2D, 0, x, y, x, y, copyWidth, copyHeight);
        } finally {
            if (read != draw) GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, read);
        }
    }

    @Override
    public void releaseResources() {
        super.releaseResources();
        if (vao != 0) GL30.glDeleteVertexArrays(vao);
        if (vertices != 0) GL15.glDeleteBuffers(vertices);
        if (indices != 0) GL15.glDeleteBuffers(indices);
        if (program != 0) ShaderHelper.deleteProgram(program);
        if (depthTexture != 0) GL11.glDeleteTextures(depthTexture);
        vao = vertices = indices = program = depthTexture = depthWidth = depthHeight = 0;
        initialized = false;
    }
}
