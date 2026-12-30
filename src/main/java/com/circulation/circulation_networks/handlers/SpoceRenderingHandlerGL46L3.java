package com.circulation.circulation_networks.handlers;

import net.minecraftforge.fml.relauncher.Side;
import net.minecraftforge.fml.relauncher.SideOnly;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL45;

import java.nio.ByteBuffer;

@SideOnly(Side.CLIENT)
public class SpoceRenderingHandlerGL46L3 extends SpoceRenderingHandlerGL32L3 {

    @Override
    protected int upload(int target, ByteBuffer data) {
        int buffer = GL45.glCreateBuffers();
        GL45.glNamedBufferStorage(buffer, data, 0);
        GL15.glBindBuffer(target, buffer);
        return buffer;
    }
}
