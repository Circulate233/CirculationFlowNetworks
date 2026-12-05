package com.circulation.circulation_networks.items;

import com.circulation.circulation_networks.api.hub.IHubPlugin;
import com.circulation.circulation_networks.client.render.HubRenderLayout;
import com.circulation.circulation_networks.network.hub.HubCapabilitys;
import com.circulation.circulation_networks.network.hub.HubPluginCapability;

import net.minecraft.util.ResourceLocation;

import org.jetbrains.annotations.Nullable;

public class ItemWideAreaChargingPlugin extends BaseItem implements IHubPlugin {

    public ItemWideAreaChargingPlugin() {
        super("wide_area_charging_plugin");
        this.setMaxStackSize(1);
    }

    @Override
    public HubPluginCapability<?> getCapability() {
        return HubCapabilitys.CHARGE_CAPABILITY;
    }

    @Override
    public @Nullable ResourceLocation getHubModelLocation() {

        return new ResourceLocation("circulation_networks", "block/" + HubRenderLayout.WIDE_AREA_PLUGIN_MODEL);

    }
}
