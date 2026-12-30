package com.circulation.circulation_networks.handlers;

import net.minecraft.launchwrapper.ITweaker;
import net.minecraft.launchwrapper.LaunchClassLoader;

import java.io.File;
import java.util.List;

/** LaunchWrapper excludes the tweaker package from transformation. Keep the target in a separate package. */
public final class EnergyMixinProbe implements ITweaker {
    @Override public void acceptOptions(List<String> args, File game, File assets, String profile) {}
    @Override public void injectIntoClassLoader(LaunchClassLoader loader) {}
    @Override public String getLaunchTarget() { return "com.circulation.circulation_networks.manager.EnergyMixinCheck"; }
    @Override public String[] getLaunchArguments() { return new String[0]; }
}
