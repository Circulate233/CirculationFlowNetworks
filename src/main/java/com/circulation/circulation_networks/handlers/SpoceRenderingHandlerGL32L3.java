package com.circulation.circulation_networks.handlers;

import net.minecraftforge.fml.relauncher.Side;
import net.minecraftforge.fml.relauncher.SideOnly;
import org.lwjgl.opengl.GL20C;

import java.nio.FloatBuffer;

@SideOnly(Side.CLIENT)
public class SpoceRenderingHandlerGL32L3 extends SpoceRenderingHandlerGL32L2 {

    @Override
    protected void setMatrix(int location, FloatBuffer data) {
        GL20C.glUniformMatrix4fv(location, false, data);
    }
}
