package com.circulation.circulation_networks.handlers;

import net.minecraftforge.fml.relauncher.Side;
import net.minecraftforge.fml.relauncher.SideOnly;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL44;

import java.nio.ByteBuffer;

@SideOnly(Side.CLIENT)
public class SpoceRenderingHandlerGL46L2 extends SpoceRenderingHandlerGL32L2 {

    @Override
    protected int upload(int target, ByteBuffer data) {
        int buffer = GL15.glGenBuffers();
        GL15.glBindBuffer(target, buffer);
        GL44.glBufferStorage(target, data, 0);
        return buffer;
    }
}
