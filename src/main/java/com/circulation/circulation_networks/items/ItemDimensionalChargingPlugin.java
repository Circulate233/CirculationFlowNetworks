package com.circulation.circulation_networks.items;

import com.circulation.circulation_networks.api.hub.IHubPlugin;
import com.circulation.circulation_networks.client.render.HubRenderLayout;
import com.circulation.circulation_networks.network.hub.HubCapabilitys;
import com.circulation.circulation_networks.network.hub.HubPluginCapability;

import net.minecraft.resources.ResourceLocation;

import org.jetbrains.annotations.Nullable;

public class ItemDimensionalChargingPlugin extends BaseItem implements IHubPlugin {

    public ItemDimensionalChargingPlugin(Properties properties) {
        super(properties.stacksTo(1));
    }

    @Override
    public HubPluginCapability<?> getCapability() {
        return HubCapabilitys.CHARGE_CAPABILITY;
    }

    @Override
    public @Nullable ResourceLocation getHubModelLocation() {

        return ResourceLocation.fromNamespaceAndPath("circulation_networks", "block/" + HubRenderLayout.DIMENSIONAL_PLUGIN_MODEL);

    }

    @Override
    public int getHubRotationPeriodTicks() {
        return 50;
    }
}
