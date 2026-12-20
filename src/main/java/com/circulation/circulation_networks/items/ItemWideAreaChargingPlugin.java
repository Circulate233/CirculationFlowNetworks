package com.circulation.circulation_networks.items;

import com.circulation.circulation_networks.CirculationFlowNetworks;
import com.circulation.circulation_networks.api.hub.IHubPlugin;
import com.circulation.circulation_networks.client.render.HubRenderLayout;
import com.circulation.circulation_networks.network.hub.HubCapabilitys;
import com.circulation.circulation_networks.network.hub.HubPluginCapability;
import net.minecraft.util.ResourceLocation;

public class ItemWideAreaChargingPlugin extends BaseItem implements IHubPlugin {

    private static final ResourceLocation HUB_MODEL = new ResourceLocation(
        CirculationFlowNetworks.MOD_ID, "block/" + HubRenderLayout.WIDE_AREA_PLUGIN_MODEL);

    public ItemWideAreaChargingPlugin() {
        super("wide_area_charging_plugin");
        this.setMaxStackSize(1);
    }

    @Override
    public HubPluginCapability<?> getCapability() {
        return HubCapabilitys.CHARGE_CAPABILITY;
    }

    @Override
    public ResourceLocation getHubModelLocation() {
        return HUB_MODEL;
    }
}
