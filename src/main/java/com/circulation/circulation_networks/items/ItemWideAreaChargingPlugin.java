package com.circulation.circulation_networks.items;

import com.circulation.circulation_networks.CirculationFlowNetworks;
import com.circulation.circulation_networks.api.hub.IHubPlugin;
import com.circulation.circulation_networks.client.render.HubRenderLayout;
import com.circulation.circulation_networks.network.hub.HubCapabilitys;
import com.circulation.circulation_networks.network.hub.HubPluginCapability;
import net.minecraft.resources.ResourceLocation;

public class ItemWideAreaChargingPlugin extends BaseItem implements IHubPlugin {

    private static final ResourceLocation HUB_MODEL = ResourceLocation.fromNamespaceAndPath(
        CirculationFlowNetworks.MOD_ID, "block/" + HubRenderLayout.WIDE_AREA_PLUGIN_MODEL);

    public ItemWideAreaChargingPlugin(Properties properties) {
        super(properties.stacksTo(1));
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
