package com.circulation.circulation_networks;

import com.circulation.circulation_networks.blocks.MultiblockShellBlock;
import com.circulation.circulation_networks.client.render.ChargingNodeRenderer;
import com.circulation.circulation_networks.client.render.ClientAnimationTicker;
import com.circulation.circulation_networks.client.render.HubRenderer;
import com.circulation.circulation_networks.client.render.NodePedestalRenderer;
import com.circulation.circulation_networks.client.render.PocketNodeItemStackRenderer;
import com.circulation.circulation_networks.client.render.PocketNodeModelCache;
import com.circulation.circulation_networks.client.render.PortNodeRenderer;
import com.circulation.circulation_networks.client.render.RelayNodeRenderer;
import com.circulation.circulation_networks.client.render.RotatingBlockModelCache;
import com.circulation.circulation_networks.client.render.RotatingModelVBORenderer;
import com.circulation.circulation_networks.events.BlockEntityLifeCycleEvent;
import com.circulation.circulation_networks.gui.GuiCirculationShielder;
import com.circulation.circulation_networks.gui.GuiHub;
import com.circulation.circulation_networks.gui.GuiMachinePriority;
import com.circulation.circulation_networks.gui.component.base.ComponentAtlas;
import com.circulation.circulation_networks.handlers.CirculationShielderRenderingHandler;
import com.circulation.circulation_networks.handlers.ConfigOverrideRenderingHandler;
import com.circulation.circulation_networks.handlers.EnergyWarningRenderingHandler;
import com.circulation.circulation_networks.handlers.ItemToolHandler;
import com.circulation.circulation_networks.handlers.NodeHighlightRenderingHandler;
import com.circulation.circulation_networks.handlers.NodeHudRenderingHandler;
import com.circulation.circulation_networks.handlers.NodeNetworkRenderingHandler;
import com.circulation.circulation_networks.handlers.PocketNodeRenderingHandler;
import com.circulation.circulation_networks.handlers.SpoceRenderingHandler;
import com.circulation.circulation_networks.handlers.SpoceRenderingHandlerGL46L3;
import com.circulation.circulation_networks.registry.CFNBlockEntityTypes;
import com.circulation.circulation_networks.registry.CFNBlocks;
import com.circulation.circulation_networks.registry.CFNItems;
import com.circulation.circulation_networks.registry.CFNMenuTypes;
import com.circulation.circulation_networks.utils.CI18n;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.server.packs.resources.ReloadableResourceManager;
import net.minecraft.server.packs.resources.ResourceManagerReloadListener;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.EntityRenderersEvent;
import net.neoforged.neoforge.client.event.ModelEvent;
import net.neoforged.neoforge.client.event.RegisterMenuScreensEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.neoforged.neoforge.client.extensions.common.IClientItemExtensions;
import net.neoforged.neoforge.client.extensions.common.RegisterClientExtensionsEvent;
import net.neoforged.neoforge.common.NeoForge;
import org.lwjgl.opengl.GL;

final class CirculationFlowNetworksClient {

    private CirculationFlowNetworksClient() {
    }

    static void init(IEventBus modEventBus) {
        java.io.File modConfigDir = new java.io.File(net.neoforged.fml.loading.FMLPaths.CONFIGDIR.get().toFile(), CirculationFlowNetworks.MOD_ID);
        ComponentAtlas.INSTANCE.configure(modConfigDir);
        Minecraft.getInstance().execute(() -> {
            registerAtlasReloadListener();
            SpoceRenderingHandler.INSTANCE = createSpoceHandler();
        });
        NeoForge.EVENT_BUS.addListener((RenderLevelStageEvent e) -> {
            if (SpoceRenderingHandler.INSTANCE != null) SpoceRenderingHandler.INSTANCE.onRenderWorldLast(e);
        });
        NeoForge.EVENT_BUS.addListener((ClientTickEvent.Pre e) -> {
            if (SpoceRenderingHandler.INSTANCE != null) SpoceRenderingHandler.INSTANCE.onClientTick(e);
        });
        NeoForge.EVENT_BUS.addListener((ClientTickEvent.Post e) -> ClientAnimationTicker.tick());
        NeoForge.EVENT_BUS.register(NodeNetworkRenderingHandler.INSTANCE);
        NeoForge.EVENT_BUS.register(EnergyWarningRenderingHandler.INSTANCE);
        NeoForge.EVENT_BUS.register(ConfigOverrideRenderingHandler.INSTANCE);
        NeoForge.EVENT_BUS.register(PocketNodeRenderingHandler.INSTANCE);
        NeoForge.EVENT_BUS.register(NodeHighlightRenderingHandler.INSTANCE);
        NeoForge.EVENT_BUS.register(NodeHudRenderingHandler.INSTANCE);
        NeoForge.EVENT_BUS.register(ItemToolHandler.INSTANCE);
        NeoForge.EVENT_BUS.register(CirculationShielderRenderingHandler.INSTANCE);
        NeoForge.EVENT_BUS.addListener(CirculationFlowNetworksClient::onBlockEntityInvalidate);
        NeoForge.EVENT_BUS.addListener(CirculationFlowNetworksClient::onClientLoggingOut);
        modEventBus.addListener(CirculationFlowNetworksClient::onRegisterMenuScreens);
        modEventBus.addListener(CirculationFlowNetworksClient::onRegisterClientExtensions);
        modEventBus.addListener(RotatingModelVBORenderer::registerInstanceShader);
        NeoForge.EVENT_BUS.addListener(RotatingModelVBORenderer::onRenderStage);
        modEventBus.addListener(RotatingBlockModelCache::onRegisterAdditionalModels);
        modEventBus.addListener(PocketNodeModelCache::onRegisterAdditionalModels);
        modEventBus.addListener((ModelEvent.BakingCompleted event) -> {
            RotatingBlockModelCache.clear();
            PocketNodeModelCache.clear();
            PocketNodeItemStackRenderer.clearCache();
        });
        modEventBus.addListener((EntityRenderersEvent.RegisterRenderers event) -> {
            event.registerBlockEntityRenderer(CFNBlockEntityTypes.RELAY_NODE, RelayNodeRenderer::new);
            event.registerBlockEntityRenderer(CFNBlockEntityTypes.LONG_DISTANCE_RELAY_NODE,
                com.circulation.circulation_networks.client.render.LongDistanceRelayNodeRenderer::new);
            event.registerBlockEntityRenderer(CFNBlockEntityTypes.CHARGING_NODE, ChargingNodeRenderer::new);
            event.registerBlockEntityRenderer(CFNBlockEntityTypes.PORT_NODE, PortNodeRenderer::new);
            event.registerBlockEntityRenderer(CFNBlockEntityTypes.HUB, HubRenderer::new);
            event.registerBlockEntityRenderer(CFNBlockEntityTypes.NODE_PEDESTAL, NodePedestalRenderer::new);
        });

        CI18n.setI18nInternal(new CI18n() {
            @Override
            protected String formatInternal(String key, Object... params) {
                return I18n.get(key, params);
            }

            @Override
            protected boolean hasKeyInternal(String key) {
                return I18n.exists(key);
            }
        });
    }

    private static void registerAtlasReloadListener() {
        var resourceManager = Minecraft.getInstance().getResourceManager();
        if (resourceManager instanceof ReloadableResourceManager reloadable) {
            reloadable.registerReloadListener((ResourceManagerReloadListener) ignored -> ComponentAtlas.INSTANCE.restart());
        }
        ComponentAtlas.INSTANCE.restart();
    }

    private static SpoceRenderingHandler createSpoceHandler() {
        return GL.getCapabilities().OpenGL45 ? new SpoceRenderingHandlerGL46L3() : new SpoceRenderingHandler();
    }


    private static void onRegisterMenuScreens(RegisterMenuScreensEvent event) {
        event.register(CFNMenuTypes.HUB_MENU, GuiHub::new);
        event.register(CFNMenuTypes.CIRCULATION_SHIELDER_MENU, GuiCirculationShielder::new);
        event.register(CFNMenuTypes.MACHINE_PRIORITY_MENU, GuiMachinePriority::new);
    }

    private static void onRegisterClientExtensions(RegisterClientExtensionsEvent event) {
        IClientItemExtensions animatedRenderer = new IClientItemExtensions() {
            @Override
            public @org.jetbrains.annotations.NotNull net.minecraft.client.renderer.BlockEntityWithoutLevelRenderer getCustomRenderer() {
                return com.circulation.circulation_networks.client.render.AnimatedNodeItemStackRenderer.getInstance();
            }
        };
        event.registerItem(animatedRenderer,
            CFNBlocks.blockRelayNode.asItem(),
            CFNBlocks.blockChargingNode.asItem(),
            CFNBlocks.blockPortNode.asItem(),
            CFNBlocks.blockNodePedestal.asItem()
        );
        IClientItemExtensions pocketNodeRenderer = new IClientItemExtensions() {
            @Override
            public @org.jetbrains.annotations.NotNull net.minecraft.client.renderer.BlockEntityWithoutLevelRenderer getCustomRenderer() {
                return PocketNodeItemStackRenderer.getInstance();
            }
        };
        event.registerItem(pocketNodeRenderer,
            CFNItems.pocketPortNode,
            CFNItems.pocketChargingNode,
            CFNItems.pocketRelayNode
        );
        event.registerBlock(MultiblockShellBlock.PARTICLE_CLIENT_EXTENSIONS, CFNBlocks.blockMultiblockShell);
    }

    private static void onClientLoggingOut(ClientPlayerNetworkEvent.LoggingOut event) {
        Minecraft.getInstance().execute(() -> {
            NodeNetworkRenderingHandler.INSTANCE.clearLinks();
            EnergyWarningRenderingHandler.INSTANCE.clear();
            ConfigOverrideRenderingHandler.INSTANCE.clear();
            PocketNodeRenderingHandler.INSTANCE.clear();
            NodeHighlightRenderingHandler.INSTANCE.clear();
            CirculationShielderRenderingHandler.INSTANCE.clear();
            RotatingModelVBORenderer.clearAll();
            ClientAnimationTicker.reset();
            if (SpoceRenderingHandler.INSTANCE != null) {
                SpoceRenderingHandler.INSTANCE.clear();
            }
        });
    }

    private static void onBlockEntityInvalidate(BlockEntityLifeCycleEvent.Invalidate event) {
        if (!event.getWorld().isClientSide()) {
            return;
        }
        RotatingModelVBORenderer.removePosition(System.identityHashCode(event.getWorld()), event.getPos());
    }

}
