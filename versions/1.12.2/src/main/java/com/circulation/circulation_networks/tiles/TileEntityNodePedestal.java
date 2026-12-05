package com.circulation.circulation_networks.tiles;

import com.circulation.circulation_networks.client.render.RotatingModelRenderHelper;
import net.minecraftforge.fml.relauncher.Side;
import net.minecraftforge.fml.relauncher.SideOnly;
import net.minecraft.util.math.AxisAlignedBB;
import org.jetbrains.annotations.NotNull;

public final class TileEntityNodePedestal extends BaseTileEntity {

    @SideOnly(Side.CLIENT)
    @Override
    public boolean hasFastRenderer() {
        return RotatingModelRenderHelper.supportsFastBatch();
    }

    @Override
    public @NotNull AxisAlignedBB getRenderBoundingBox() {
        return new AxisAlignedBB(pos.add(-1, -1, -1), pos.add(2, 2, 2));
    }

    @Override
    public double getMaxRenderDistanceSquared() {
        return 4096.0D;
    }

    @Override
    public boolean canRenderBreaking() {
        return false;
    }
}
