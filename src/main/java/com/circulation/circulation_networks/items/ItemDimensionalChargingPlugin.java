package com.circulation.circulation_networks.items;

import com.circulation.circulation_networks.CirculationFlowNetworks;
import com.circulation.circulation_networks.api.hub.IHubPlugin;
import com.circulation.circulation_networks.client.render.HubRenderLayout;
import com.circulation.circulation_networks.network.hub.HubCapabilitys;
import com.circulation.circulation_networks.network.hub.HubPluginCapability;
import net.minecraft.resources.Identifier;

public class ItemDimensionalChargingPlugin extends BaseItem implements IHubPlugin {

    private static final Identifier HUB_MODEL = Identifier.fromNamespaceAndPath(
        CirculationFlowNetworks.MOD_ID, "block/" + HubRenderLayout.DIMENSIONAL_PLUGIN_MODEL);

    public ItemDimensionalChargingPlugin(Properties properties) {
        super(properties.stacksTo(1));
    }

    @Override
    public HubPluginCapability<?> getCapability() {
        return HubCapabilitys.CHARGE_CAPABILITY;
    }

    @Override
    public Identifier getHubModelLocation() {
        return HUB_MODEL;
    }

    @Override
    public int getHubRotationPeriodTicks() {
        return 50;
    }
}
