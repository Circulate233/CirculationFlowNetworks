package com.circulation.circulation_networks.api.hub;

import org.jetbrains.annotations.Nullable;

/** Read-only, live plugin data for one hub. Capability keys use object identity. */
public interface HubMetadata {

    boolean hasKey(HubPluginCapability<?> capability);

    @Nullable
    <T> T get(HubPluginCapability<T> capability);
}
