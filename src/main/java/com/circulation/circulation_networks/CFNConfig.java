package com.circulation.circulation_networks;

import net.minecraftforge.common.config.Config;

@Config(modid = CirculationFlowNetworks.MOD_ID)
public final class CFNConfig {

    @Config.Name("Node")
    public static final Node NODE = new Node();

    @Config.Name("Shielder")
    public static final Shielder SHIELDER = new Shielder();

    @Config.Name("EnergyBlacklist")
    @Config.Comment({
        "能源实体黑名单（完全限定名或类名前缀）",
        "黑名单中的TileEntity不会被识别为能源容器",
        "示例：",
        "  - 'com.example.CustomEnergyTile' 精确匹配",
        "  - 'com.example' 前缀匹配，包含所有以此开头的类",
        "",
        "Energy entity blacklist (fully qualified name or class name prefix)",
        "TileEntitys in the blacklist will not be recognized as energy containers",
        "Examples:",
        "  - 'com.example.CustomEnergyTile' Exact match",
        "  - 'com.example' Prefix match, includes all classes starting with this"
    })
    public static String[] classNames = new String[]{"sonar.fluxnetworks.common.tileentity.TileFluxCore"};

    @Config.Name("EnergySupplyBlacklist")
    @Config.Comment({
        "通用能源供应节点的能源设备黑名单（完全限定名或类名前缀）",
        "被匹配的能源设备只能由专用节点（覆写了 isBlacklisted 方法的节点）建立连接，",
        "普通供应节点对这些设备无效。",
        "",
        "Energy device blacklist for generic supply nodes (non-specialized).",
        "Matched devices can ONLY be connected by specialized nodes that override isBlacklisted.",
        "Examples:",
        "  - 'com.example.AdvancedEnergyTile' Exact match",
        "  - 'com.example.advanced' Prefix match"
    })
    public static String[] supplyClassNames = new String[]{};

    @Config.Name("EnergyParallelWhitelist")
    @Config.RequiresMcRestart
    @Config.Comment({
        "允许并行处理的能源方块实体类（全限定名精确匹配）。",
        "类名后加 @base 可同时匹配该类及其子类或接口的实现类。",
        "缺失的类将被忽略，黑名单优先于白名单。",
        "Energy block entity classes allowed to run in parallel (exact fully qualified class names).",
        "Append @base to include subclasses or interface implementations.",
        "Missing classes are ignored. The parallel blacklist takes precedence."
    })
    public static String[] energyParallelWhitelist = new String[]{};

    @Config.Name("EnergyParallelBlacklist")
    @Config.RequiresMcRestart
    @Config.Comment({
        "禁止并行处理的能源方块实体类（全限定名精确匹配）。",
        "类名后加 @base 可同时匹配该类及其子类或接口的实现类。",
        "Energy block entity classes excluded from parallel handling (exact fully qualified class names).",
        "Append @base to include subclasses or interface implementations."
    })
    public static String[] energyParallelBlacklist = new String[]{};

    @Config.Name("EnergyWorkerThreads")
    @Config.RangeInt(min = -1)
    @Config.Comment({
        "能源工作线程数。-1 按实际耗时选择串行或并行，容量为 JVM 可用处理器数减一。0 禁用并行，正数手动指定容量。",
        "Energy workers. -1 selects serial or parallel execution by measured time with up to the available JVM processors minus one. 0 disables workers. A positive value sets the capacity."
    })
    public static int energyWorkerThreads = -1;

    @Config.Name("EnergyParallelThreshold")
    @Config.RangeInt(min = 1)
    @Config.Comment({"考虑并行处理所需的最少合资格任务数。", "Minimum number of eligible tasks to consider parallel preparation."})
    public static int energyParallelThreshold = 64;

    @Config.Name("EnergyTaskBatchSize")
    @Config.RangeInt(min = 1)
    @Config.Comment({"每批能源任务的大小。", "Number of energy tasks per batch."})
    public static int energyTaskBatchSize = 16;

    @Config.Name("EnergyPrefetchWindow")
    @Config.RangeInt(min = 1)
    @Config.Comment({"能源任务预取窗口大小。", "Energy task prefetch window size."})
    public static int energyPrefetchWindow = 256;

    @Config.Name("EnergyBatchesPerWorker")
    @Config.RangeInt(min = 1)
    @Config.Comment({"每个能源工作线程的批任务数。", "Energy task batches per worker."})
    public static int energyBatchesPerWorker = 4;

    @Config.Name("EnergyUnknownLimit")
    @Config.RangeInt(min = 1)
    @Config.Comment({
        "无法只读取得上限时，每个物理账户每方向每 Tick 的真实传输上限（FE）。",
        "Maximum FE per physical account, direction and tick when no read-only limit is available."
    })
    public static int energyUnknownLimit = 65_536;

    @Config.Name("defaultEnergyUnitDisplay")
    @Config.Comment({
        "默认能源单位显示（精确匹配单位字符串）",
        "注册表锁定后会将该单位提升到显示列表首位",
        "Default energy unit display (exact unit string match)",
        "After registry lock, the matched unit will be moved to the first display slot"
    })
    public static String defaultEnergyUnitDisplay = "FE";

    public static class Node {

        @Config.Name("Rendering")
        public final RenderingConfig rendering = new RenderingConfig();

        @Config.Name("PortNode")
        public final PortNodeConfig portNode = new PortNodeConfig();

        @Config.Name("ChargingNode")
        public final ChargingNodeConfig chargingNode = new ChargingNodeConfig();

        @Config.Name("RelayNode")
        public final RelayNodeConfig relayNode = new RelayNodeConfig();

        @Config.Name("Hub")
        public final HubConfig hub = new HubConfig();

        public static class PortNodeConfig {
            @Config.Comment({"环流端口节点的能量范围", "Energy range of Circulation Port Node"})
            @Config.Name("energyScope")
            @Config.RangeDouble(min = 0.1, max = 48)
            public double energyScope = 12;

            @Config.Comment({"环流端口节点的链接范围", "Link range of Circulation Port Node"})
            @Config.Name("linkScope")
            @Config.RangeDouble(min = 0.1, max = 48)
            public double linkScope = 18;
        }

        public static class ChargingNodeConfig {
            @Config.Comment({"环流充能节点的充能范围", "Charging range of Circulation Charging Node"})
            @Config.Name("chargingScope")
            @Config.RangeDouble(min = 1, max = 48)
            public double chargingScope = 7.5;

            @Config.Comment({"环流充能节点的链接范围", "Link range of Circulation Charging Node"})
            @Config.Name("linkScope")
            @Config.RangeDouble(min = 1, max = 48)
            public double linkScope = 12;
        }

        public static class RelayNodeConfig {
            @Config.Comment({"环流中继节点的链接范围", "Link range of Circulation Relay Node"})
            @Config.Name("linkScope")
            @Config.RangeDouble(min = 1, max = 96)
            public double linkScope = 20;
        }

        public static class HubConfig {
            @Config.Comment({"中枢的能量范围", "Energy range of Hub"})
            @Config.Name("energyScope")
            @Config.RangeDouble(min = 1, max = 48)
            public double energyScope = 15;

            @Config.Comment({"中枢的充能范围", "Charging range of Hub"})
            @Config.Name("chargingScope")
            @Config.RangeDouble(min = 1, max = 48)
            public double chargingScope = 12;

            @Config.Comment({"中枢的链接范围", "Link range of Hub"})
            @Config.Name("linkScope")
            @Config.RangeDouble(min = 1, max = 48)
            public double linkScope = 24;
        }

        public static class RenderingConfig {
            @Config.Comment({
                "是否为中继节点与节点基座启用动态模型渲染",
                "关闭后会退回静态方块/物品模型，用于排查或降低渲染开销",
                "",
                "Whether to enable animated model rendering for relay nodes and node pedestals.",
                "When disabled, they fall back to static block/item models for debugging or lower render cost."
            })
            @Config.Name("animatedSpecialModels")
            public boolean animatedSpecialModels = true;

            @Config.Comment({
                "是否显示机器缺电图标。客户端关闭后忽略缺电数据包，服务端关闭后停止检测和发送缺电告警。",
                "Show low-power icons above machines. Disabling this on the client ignores warning packets.",
                "Disabling it on the server skips warning checks and stops sending warning packets to all players."
            })
            @Config.Name("energyWarningIcons")
            public volatile boolean energyWarningIcons = true;
        }
    }

    public static class Shielder {
        @Config.Comment({"环流屏蔽仪的最大范围", "Max range of Circulation Shielder"})
        @Config.Name("maxScope")
        @Config.RangeInt(min = 0, max = 16)
        public int maxScope = 8;
    }

}
