# 开发者 API

[English](developer-api-en.md) | **中文**

环流网络（Circulation Flow Networks）模组提供了一套完整的 API 供其他模组集成自定义能源体系、扩展节点类型和查询网络状态。

本文只适用于 Minecraft Forge 1.12.2。使用仓库根目录的 Gradle Wrapper 构建。公开接口位于 `com.circulation.circulation_networks.api` 及其子包。世界状态查询和修改应在对应游戏主线程执行。

**升级提示**　旧能源处理器需要按[数值接口迁移](#数值接口迁移)重新编译。`HandlerBindingPolicy` 和 `HandlerInvalidationSink` 已移至 `api` 包。中枢数据类型移至 `api.hub`，交互统计改用 [IInteraction](#iinteraction)。

---

## 目录

- [快速开始](#快速开始)
- [API 类方法总览](#api-类方法总览)
    - [节点查询](#节点查询)
    - [能量供应节点](#能量供应节点)
    - [中枢频道](#中枢频道)
    - [能量类型判断](#能量类型判断)
    - [注册](#注册)
- [节点接口](#节点接口)
    - [INode](#inode)
    - [IMachineNode](#imachinenode)
    - [IEnergySupplyNode](#ienergysupplynode)
    - [IHubNode](#ihubnode)
    - [IChargingNode](#ichargingnode)
    - [NodeType\<N\>](#nodetypen)
    - [NodeContext](#nodecontext)
    - [NodeDeserializer](#nodedeserializer)
    - [NodeCreator](#nodecreator)
- [方块实体接口](#方块实体接口)
    - [INodeBlockEntity](#inodeblockentity)
    - [IMachineNodeBlockEntity](#imachinenodeblockentity)
    - [IHubNodeBlockEntity](#ihubnodeblockentity)
    - [ICirculationShielderBlockEntity](#icirculationshielderblockentity)
- [能量系统](#能量系统)
    - [IEnergyHandler](#ienergyhandler)
        - [数值接口迁移](#数值接口迁移)
        - [绑定和生命周期](#绑定和生命周期)
    - [IEnergyHandlerManager](#ienergyhandlermanager)
        - [并行准备](#并行准备)
    - [EnergyAmount](#energyamount)
    - [EnergyAmounts](#energyamounts)
    - [ConstantEnergyAmount](#constantenergyamount)
- [中枢系统](#中枢系统)
    - [IHubPlugin](#ihubplugin)
    - [IHubChannel](#ihubchannel)
    - [HubPermissionLevel](#hubpermissionlevel)
    - [PermissionMode](#permissionmode)
    - [ChargingDefinition](#chargingdefinition)
    - [ChargingPreference](#chargingpreference)
    - [快照类](#快照类)
- [Tick 接口](#tick-接口)
    - [ClientTickMachine](#clienttickmachine)
    - [ServerTickMachine](#servertickmachine)
- [网格接口](#网格接口)
    - [IGrid](#igrid)
    - [IInteraction](#iinteraction)

---

## 快速开始

```java
import com.circulation.circulation_networks.api.API;
import com.circulation.circulation_networks.api.IEnergyHandler;
import com.circulation.circulation_networks.api.IEnergyHandlerManager;
import com.circulation.circulation_networks.api.node.INode;
import it.unimi.dsi.fastutil.objects.ReferenceSet;

// 注册自定义能源处理器
// 1.12.2：在 init 阶段调用，postInit 锁定前完成注册
API.registerEnergyHandler(myEnergyHandlerManager);

// 查询方块实体的能量处理器管理器
IEnergyHandlerManager mgr = API.getEnergyManager(tileEntity);

// 查询物品堆的能量处理器管理器
IEnergyHandlerManager itemMgr = API.getEnergyManager(itemStack);

// 判断方块实体是否为已注册的能源容器
boolean isEnergy = API.isEnergyTileEntity(tileEntity);

// 获取指定坐标处的节点
INode node = API.getNodeAt(world, pos);

// 获取所有活跃节点
ReferenceSet<INode> allNodes = API.getAllNodes();
```

---

## API 类方法总览

`com.circulation.circulation_networks.api.API` 是唯一的公开 API 入口类，所有方法均为 `static`。该类的方法名保证不会被重命名。

### 节点查询

| 方法签名                                                                                               | 说明                        |
|----------------------------------------------------------------------------------------------------|---------------------------|
| `@Nullable INode getNodeAt(@NotNull World world, @NotNull BlockPos pos)`                           | 根据坐标获取节点。可以获取到未被加载区块内的节点。 |
| `@NotNull ReferenceSet<INode> getAllNodes()`                                                       | 返回当前所有处于活跃状态的节点。          |
| `@NotNull Collection<IGrid> getAllGrids()`                                                         | 返回当前所有处于可用状态的网格。          |
| `@NotNull ReferenceSet<INode> getNodesCoveringPos(@NotNull World world, @NotNull BlockPos pos)`    | 获取链接范围覆盖指定位置所在区块的所有节点。    |
| `@NotNull ReferenceSet<INode> getNodesCoveringChunk(@NotNull World world, int chunkX, int chunkZ)` | 获取链接范围覆盖指定区块的所有节点。        |
| `@NotNull ReferenceSet<INode> getNodesInChunk(@NotNull World world, int chunkX, int chunkZ)`       | 返回位于指定区块内的所有活跃节点。         |

### 能量供应节点

| 方法签名                                                                                                               | 说明                                                   |
|--------------------------------------------------------------------------------------------------------------------|------------------------------------------------------|
| `@NotNull ReferenceSet<IEnergySupplyNode> getEnergyNodes(@NotNull World world, @NotNull BlockPos pos)`             | 返回供能范围覆盖指定位置所在区块的所有能量供应节点。                           |
| `@NotNull ReferenceSet<IEnergySupplyNode> getEnergyNodes(@NotNull World world, int chunkX, int chunkZ)`            | 返回供能范围覆盖指定区块的所有能量供应节点。                               |
| `@Deprecated @NotNull ReferenceSet<IEnergySupplyNode> getEnergyNodes(@NotNull World world, @NotNull ChunkPos pos)` | **已弃用**。使用 chunk 坐标或 `BlockPos` 重载代替。                |
| `@NotNull Set<CFNBlockEntityEx> getMachinesSuppliedBy(@NotNull IEnergySupplyNode node)`                                  | 返回指定能量供应节点当前所链接的所有设备。返回集可能包含同时拥有 `IMachineNode` 的实体。 |

### 中枢频道

| 方法签名                                                                    | 说明                                            |
|-------------------------------------------------------------------------|-----------------------------------------------|
| `@NotNull ReferenceSet<IGrid> getChannelGrids(@NotNull UUID channelId)` | 返回频道中活动网格的实时视图，频道不存在时返回空集合。请勿修改集合。 |

### 能量类型判断

| 方法签名                                                                                | 说明                                                      |
|-------------------------------------------------------------------------------------|---------------------------------------------------------|
| `boolean isEnergyBlacklisted(@NotNull TileEntity blockEntity)`                      | 判断方块实体是否位于能源全局黑名单中。黑名单实体不会被任何节点识别为能源容器。                 |
| `boolean isSupplyBlacklisted(@NotNull TileEntity blockEntity)`                      | 判断方块实体是否位于供应节点黑名单中。黑名单实体只能由覆写了 `isBlacklisted` 的专用节点连接。 |
| `boolean isEnergyItem(@NotNull ItemStack stack)`                                    | 判断物品堆是否为受能量处理器管理的能源物品。                                  |
| `boolean isEnergyTileEntity(@NotNull TileEntity blockEntity)`                       | 判断方块实体是否为受能量处理器管理的能源容器。                                 |
| `@Nullable IEnergyHandlerManager getEnergyManager(@NotNull TileEntity blockEntity)` | 获取适用于指定方块实体的能量处理器管理器，无匹配时返回 `null`。                     |
| `@Nullable IEnergyHandlerManager getEnergyManager(@NotNull ItemStack stack)`        | 获取适用于指定物品堆的能量处理器管理器，无匹配时返回 `null`。                      |

### 注册

| 方法签名                                                                                                                                    | 说明                                                            |
|-----------------------------------------------------------------------------------------------------------------------------------------|---------------------------------------------------------------|
| `void registerEnergyHandler(IEnergyHandlerManager manager)` | 在 Forge `init` 期间注册，`postInit` 锁定。 |
| `registerParallelWhitelist(Class<?>)`、`registerParallelWhitelistBase(Class<?>)` | 并行白名单，分别匹配精确类型和包含派生类型的规则。 |
| `registerParallelBlacklist(Class<?>)`、`registerParallelBlacklistBase(Class<?>)` | 并行黑名单，优先于全部白名单。 |
| `void registerNodeType(@NotNull NodeType<? extends INode> nodeType, @NotNull NodeDeserializer function, @NotNull NodeCreator creator)` | 注册自定义节点类型及其 NBT 反序列化函数和运行时创建函数。可在世界中创建的节点类型应提供 `NodeCreator`。 |
| `void registerPocketNodeItem(@NotNull NodeType<? extends INode> nodeType, @NotNull Item item)`                                          | 注册节点类型到口袋节点物品的映射。仅允许口袋节点形态的类型应注册此映射。                          |

---

## 节点接口

### INode

`com.circulation.circulation_networks.api.node.INode`

所有节点的基础接口，定义了节点的位置、世界、链接范围、邻居管理及网格归属。

| 方法                                | 返回类型                   | 说明              |
|-----------------------------------|------------------------|-----------------|
| `getPos()`                        | `@NotNull BlockPos`    | 节点的方块坐标         |
| `getVec3d()`                      | `@NotNull Vec3d`       | 节点的精确向量坐标       |
| `getWorld()`                      | `@NotNull World`       | 节点所在的世界         |
| `getDimensionId()`                | `int`                  | 默认实现：获取世界的维度 ID |
| `getSerializedDimensionKey()`     | `@NotNull String`      | 默认实现：获取序列化的维度键  |
| `getNodeType()`                   | `@NotNull NodeType<?>` | 节点类型标识          |
| `getVisualId()`                   | `@NotNull String`      | 视觉标识（通常为注册表 ID） |
| `serialize()`                     | `NBTTagCompound`       | 将节点序列化为 NBT     |
| `isActive()`                      | `boolean`              | 节点是否处于活跃状态      |
| `setActive(boolean)`              | `void`                 | 设置节点活跃状态        |
| `getLinkScope()`                  | `double`               | 链接范围（方块距离）      |
| `getLinkScopeSq()`                | `double`               | 链接范围的平方（用于距离检测） |
| `getNeighbors()`                  | `ReferenceSet<INode>`  | 当前已链接的邻居节点      |
| `addNeighbor(INode)`              | `void`                 | 添加邻居链接          |
| `removeNeighbor(INode)`           | `void`                 | 移除邻居链接          |
| `clearNeighbors()`                | `void`                 | 清空所有邻居链接        |
| `getGrid()`                       | `IGrid`                | 节点所属的网格         |
| `setGrid(IGrid)`                  | `void`                 | 设置节点的网格归属       |
| `getCustomName()`                 | `@Nullable String`     | 节点的自定义名称        |
| `setCustomName(@Nullable String)` | `void`                 | 设置自定义名称         |
| `distanceSq(INode)`               | `double`               | 与另一节点的距离平方      |
| `distanceSq(BlockPos)`            | `double`               | 与坐标的距离平方        |
| `distanceSq(Vec3d)`               | `double`               | 与向量的距离平方        |
| `linkScopeCheck(INode)`           | `LinkType`             | 检查两个节点的链接范围关系   |

**内部枚举 `LinkType`**：

| 值            | 说明          |
|--------------|-------------|
| `DOUBLY`     | 双向可链接       |
| `A_TO_B`     | 仅 A 的范围可达 B |
| `B_TO_A`     | 仅 B 的范围可达 A |
| `DISCONNECT` | 双方均不可达      |

---

### IMachineNode

`com.circulation.circulation_networks.api.node.IMachineNode extends IEnergySupplyNode`

机器节点接口，表示节点所在的方块位置本身就是一个能源机器端点。它继承 `IEnergySupplyNode` 的供能能力，同时要求该节点自己的方块实体直接暴露能源处理器。

| 方法          | 返回类型                        | 说明                                |
|-------------|-----------------------------|-----------------------------------|
| `getType()` | `IEnergyHandler.EnergyType` | 节点的能量类型（SEND / RECEIVE / STORAGE） |

这类节点通常不应允许口袋节点形态。

继承自 `IEnergySupplyNode` 和 `INode` 的所有方法。

---

### IEnergySupplyNode

`com.circulation.circulation_networks.api.node.IEnergySupplyNode extends INode`

能量供应节点接口，标识该节点可在供能范围内与周围设备进行能量交互。

| 方法                           | 返回类型      | 说明                   |
|------------------------------|-----------|----------------------|
| `getEnergyScope()`           | `double`  | 供能范围（方块距离）           |
| `getEnergyScopeSq()`         | `double`  | 供能范围的平方              |
| `supplyScopeCheck(BlockPos)` | `boolean` | 默认实现：判断坐标是否在供能范围内    |
| `isBlacklisted(TileEntity)`  | `boolean` | 默认实现：检查方块实体是否在供应黑名单中 |

---

### IHubNode

`com.circulation.circulation_networks.api.node.IHubNode extends IEnergySupplyNode, IChargingNode`

中枢节点接口。一个网络中只能存在一个中枢节点。中枢节点同时具有能量供应和玩家充能能力。

> **唯一内部实现**：此接口只有 `HubNode` 这一内部实现类，外部模组不应实现此接口，仅供查询和交互使用。

| 方法                                                    | 返回类型                            | 说明                            |
|-------------------------------------------------------|---------------------------------|-------------------------------|
| `getPermissionMode()`                                 | `PermissionMode`                | 权限模式（PUBLIC / TEAM / PRIVATE） |
| `setPermissionMode(PermissionMode)`                   | `void`                          | 设置权限模式                        |
| `getPlugins()`                                        | `IItemHandler`                  | 获取插件物品栏                       |
| `getHubData()`                                        | `HubMetadata`                   | 获取中枢元数据                       |
| `hasPluginCapability(HubPluginCapability<?>)`         | `boolean`                       | 默认实现：检查是否拥有指定插件能力             |
| `getPluginCapabilityData(HubPluginCapability<T>)`     | `T`                             | 默认实现：获取插件能力数据                 |
| `getChannelId()`                                      | `@NotNull UUID`                 | 频道 UUID                       |
| `setChannelId(@NotNull UUID)`                         | `void`                          | 设置频道 UUID                     |
| `getChannelName()`                                    | `@NotNull String`               | 频道名称                          |
| `setChannelName(@NotNull String)`                     | `void`                          | 设置频道名称                        |
| `getChargingPreference(UUID)`                         | `@NotNull ChargingPreference`   | 获取指定玩家的充能偏好                   |
| `setChargingPreference(UUID, ChargingPreference)`     | `void`                          | 设置玩家充能偏好                      |
| `getChargingState(UUID, ChargingDefinition)`          | `boolean`                       | 获取指定玩家某充能槽位的开关状态              |
| `setChargingState(UUID, ChargingDefinition, boolean)` | `void`                          | 设置充能槽位状态                      |
| `getOwner()`                                          | `@Nullable UUID`                | 中枢所有者                         |
| `setOwner(@Nullable UUID)`                            | `void`                          | 设置所有者                         |
| `getExplicitPermission(UUID)`                         | `@Nullable HubPermissionLevel`  | 获取指定玩家的显式权限等级                 |
| `getExplicitPermissions()`                            | `Map<UUID, HubPermissionLevel>` | 获取所有玩家的显式权限映射                 |
| `setExplicitPermission(UUID, HubPermissionLevel)`     | `void`                          | 设置玩家的显式权限                     |
| `removeExplicitPermission(UUID)`                      | `void`                          | 移除玩家的显式权限                     |
| `getPermissionLevel(UUID)`                            | `HubPermissionLevel`            | 获取玩家的最终权限等级（综合显式权限和权限模式）      |
| `canEditPermissions(UUID)`                            | `boolean`                       | 玩家是否可编辑权限                     |
| `getPlayerPreferences()`                              | `Map<UUID, ChargingPreference>` | 获取所有本地玩家充能配置（无频道时使用）          |

---

### IChargingNode

`com.circulation.circulation_networks.api.node.IChargingNode extends INode`

充能节点接口，标识该节点可向范围内的玩家物品充能。

| 方法                             | 返回类型      | 说明                    |
|--------------------------------|-----------|-----------------------|
| `getChargingScope()`           | `double`  | 充能范围（方块距离）            |
| `getChargingScopeSq()`         | `double`  | 默认实现：充能范围的平方，实现类应缓存此值 |
| `chargingScopeCheck(BlockPos)` | `boolean` | 默认实现：判断坐标是否在充能范围内     |

---

### NodeType\<N\>

`com.circulation.circulation_networks.api.node.NodeType<N extends INode>`

节点类型标识接口，用于注册和区分不同类型的节点。

| 方法                      | 返回类型                | 说明                                                     |
|-------------------------|---------------------|--------------------------------------------------------|
| `id()`                  | `@NotNull String`   | 节点类型的唯一标识符                                             |
| `nodeClass()`           | `@NotNull Class<N>` | 节点类的 Class 对象                                          |
| `allowsPocketNode()`    | `boolean`           | 是否允许该类型以口袋节点形态存在。像 `IMachineNode` 这类节点类型通常应返回 `false`。 |
| `fallbackVisualId()`    | `@NotNull String`   | 节点在口袋节点恢复、客户端回退显示和物品回退链路中使用的视觉标识。                      |
| `getId()`               | `@NotNull String`   | 默认实现：等同于 `id()`                                        |
| `getNodeClass()`        | `@NotNull Class<N>` | 默认实现：等同于 `nodeClass()`                                 |
| `getFallbackVisualId()` | `@NotNull String`   | 默认实现：等同于 `fallbackVisualId()`                          |
| `matches(INode)`        | `boolean`           | 默认实现：检查节点是否为此类型                                        |
| `cast(INode)`           | `@NotNull N`        | 默认实现：将节点强转为此类型                                         |

### NodeContext

`com.circulation.circulation_networks.api.node.NodeContext`

节点创建上下文，封装了创建节点所需的世界、坐标、默认名称和视觉标识。

| 方法                                    | 返回类型                 | 说明                  |
|---------------------------------------|----------------------|---------------------|
| `fromWorld(World, BlockPos)`          | `static NodeContext` | 从世界和坐标自动解析默认名称及视觉标识 |
| `of(World, BlockPos, String, String)` | `static NodeContext` | 手动指定所有参数            |
| `getWorld()`                          | `@NotNull World`     | 获取世界                |
| `getPos()`                            | `@NotNull BlockPos`  | 获取坐标                |
| `getDefaultName()`                    | `@NotNull String`    | 获取默认名称（通常为方块本地化名称）  |
| `getVisualId()`                       | `@NotNull String`    | 获取视觉标识（通常为方块注册表 ID） |

---

### NodeDeserializer

`com.circulation.circulation_networks.api.NodeDeserializer`

函数式接口，继承自 `Function<NBTTagCompound, INode>`，用于从 NBT 数据反序列化节点。

通过 `API.registerNodeType()` 注册。

---

### NodeCreator

`com.circulation.circulation_networks.api.NodeCreator`

函数式接口，继承自 `Function<NodeContext, INode>`，用于在运行时创建新节点实例（如放置方块、绑定方块实体或恢复口袋节点时）。

通过 `API.registerNodeType()` 注册。可在世界中创建或恢复的节点类型应提供该创建器。

---

## 方块实体接口

### INodeBlockEntity

`com.circulation.circulation_networks.api.INodeBlockEntity`

节点方块实体基础接口，方块实体实现此接口以表明其关联了一个网络节点。

| 方法                 | 返回类型       | 说明                  |
|--------------------|------------|---------------------|
| `getNode()`        | `INode`    | 获取关联的节点             |
| `getNodePos()`     | `BlockPos` | 获取节点坐标              |
| `getNodeWorld()`   | `World`    | 获取节点所在的世界           |
| `nodeValidate()`   | `void`     | 节点方块实体加载/校验时的生命周期回调 |
| `nodeInvalidate()` | `void`     | 节点方块实体失效/卸载时的生命周期回调 |

---

### IMachineNodeBlockEntity

`com.circulation.circulation_networks.api.IMachineNodeBlockEntity extends INodeBlockEntity`

机器节点方块实体接口，表示该方块实体自身就是 `IMachineNode` 对应的能源机器端点。

| 方法                   | 返回类型             | 说明                                       |
|----------------------|------------------|------------------------------------------|
| `getNode()`          | `IMachineNode`   | 获取关联的机器节点（覆写返回类型）                        |
| `getEnergyHandler()` | `IEnergyHandler` | 返回方块实体长期持有的处理器。同一绑定期间返回相同实例，资源在 `unbindBlockEntity()` 中释放。 |

---

### IHubNodeBlockEntity

`com.circulation.circulation_networks.api.IHubNodeBlockEntity extends INodeBlockEntity`

中枢节点方块实体接口。

| 方法             | 返回类型           | 说明                |
|----------------|----------------|-------------------|
| `getNode()`    | `IHubNode`     | 获取关联的中枢节点（覆写返回类型） |
| `getPlugins()` | `IItemHandler` | 获取中枢插件物品栏         |

---

### ICirculationShielderBlockEntity

`com.circulation.circulation_networks.api.ICirculationShielderBlockEntity`

环流屏蔽仪方块实体接口。环流屏蔽仪阻止其范围内的节点自动链接。

| 方法                     | 返回类型       | 说明           |
|------------------------|------------|--------------|
| `checkScope(BlockPos)` | `boolean`  | 判断坐标是否在屏蔽范围内 |
| `isActive()`           | `boolean`  | 屏蔽仪是否处于工作状态  |
| `getScope()`           | `int`      | 获取屏蔽范围（方块距离） |
| `isShowingRange()`     | `boolean`  | 是否正在显示范围可视化  |
| `getPos()`             | `BlockPos` | 屏蔽仪的坐标       |

---

## 能量系统

### IEnergyHandler

本分支的 Forge 1.12.2 能源处理器需要重新编译。注册时会检查 `getEnergyHandlerClass()` 声明的类，并列出缺少的具体方法。旧数值接口没有自动包装桥接。

[可编译的发电机、处理器和管理器示例](../src/test/java/com/circulation/circulation_networks/registry/ExampleEnergyHandlerTest.java)演示了数值模式选择、设备停用时跳过本轮工作，以及换绑后如何读取新设备的标记。

#### 数值接口迁移

每套数值类型都必须实现四个方法。表中 `m` 表示可空的 `api.hub.HubMetadata`，最大请求量和返回值均使用首列类型，数值单位为网络内部的 FE。

| 类型 | 提取上界 | 接收上界 | 实际提取 | 实际接收 |
|---|---|---|---|---|
| `int` | `canExtractInt(m)` | `canReceiveInt(m)` | `extractInt(maximum, m)` | `receiveInt(maximum, m)` |
| `long` | `canExtractLong(m)` | `canReceiveLong(m)` | `extractLong(maximum, m)` | `receiveLong(maximum, m)` |
| `EnergyAmount` | `canExtractBig(m)` | `canReceiveBig(m)` | `extractBig(maximum, m)` | `receiveBig(maximum, m)` |

把原来的 `canExtractValue`、`canReceiveValue` 迁移到两列上界查询方法，把 `extractEnergy`、`receiveEnergy` 迁移到两列实际方法。在 `getNumericType(m)` 中返回 `EnergyNumericType.INT`、`LONG` 或 `BIG`。调度器在本轮首次查询时确定类型，范围要覆盖本轮经单位转换后可能出现的预算和单次收发量。固定范围设备可返回固定类型。

```java
public EnergyNumericType getNumericType(HubMetadata m) {
    return generator.stored <= Integer.MAX_VALUE ? EnergyNumericType.INT : EnergyNumericType.LONG;
}

public boolean hasReadOnlyLimits() { return true; }
public long canExtractLong(HubMetadata m) { return generator.stored; }

public long extractLong(long maximum, HubMetadata m) {
    long actual = Math.min(generator.stored, Math.max(0L, maximum));
    generator.stored -= actual;
    if (actual > 0) generator.markDirty();
    return actual;
}
```

- 两端分别使用自己声明的数值路径。以 LONG 发电机和 INT 用电器为例，调度器取双方可传额度的较小值，再分别调用 `extractLong` 和 `receiveInt`。九种组合都遵循同一原则。
- 仅当全部数值查询都只读储量、空余容量或额定限额时，才让 `hasReadOnlyLimits()` 返回 `true`。这些方法返回非负上界，不能调用模拟收发。预读结果可能不被使用。布尔配对方法只检查双方能否配对。
- 默认值为 `false`。此时调度器跳过处理器的数值上界查询，采用 `EnergyUnknownLimit` 限制真实请求，默认每个物理账户每方向每 Tick 65,536 FE。返回只读上界与设备能否在工作线程准备各自独立。
- 实际收发返回 `[0, maximum]` 中的数量。正数只扣除实际成交量。普通队列中，双方都有余额时可继续向同一端收发。预算归零或真实返回 0 时，本轮该方向停止，其他网格和入口也会看到同一个耗尽状态。拒绝某个配对不会耗尽该方向。未接收的电留在来源账户，后续优先抵扣。
- 若设备限制每 Tick 累计收发量，请在只读上界和真实收发中考虑当轮剩余额度。普通队列没有额外的正数成交次数限制。预算为 100 FE、每次最多接收 35 FE 的设备可以在一轮内依次接收 35、35、30 FE。
- 初始化无法确认角色时可以模拟探测。仍不确定的方向延迟复查。普通传输、物品充能和缺电告警都不能调用模拟收发。
- 缺电提示只考虑结算后仍有未满足只读需求的账户。若只读上界来自估算，或结算时设备已从其他来源充满，可以让 `hasUnmetReceiveDemand()` 返回 `false`。它默认返回 `true`，只在主线程为被观察账户确认提示，不影响收发和退款。未声明只读上界的处理器不会因为兜底额度触发提示。
- BIG 方法的 `maximum` 由调用方持有。处理器不能保存、修改或回收它。返回独立结果或不可变常量，调用方负责回收可变结果。
- 同一物理后端在多个网格中共用一份预算。切换数值类型保留已有预留。延迟接收按最终实际接受量统计，拒收量从最后一笔开始依次退回来源。
- 只接受一定大小的能量包时，请返回真实接收量。普通即时接收端拒绝不足额输入后，调度器可以从下一轮起按优先级把多个来源合为一次输入。调用仍受本轮上界限制，已接受的量按来源依次结算。需要区分提供方时，使用显式配对策略。
- FE 固定使用 INT。Ender IO 按单次物理收发的 int 上限调度。MMCE 按上限使用 INT 或 LONG。IC2 按 1 EU 等于 4 FE 换算，Mekanism 按 2.5 J 等于 1 FE 换算。AE2 使用 `PowerUnits` 换算后选择范围。

#### 手动标记洁净

`IEnergyHandler.isClean()` 默认返回 `false`，标准 FE 也始终返回 `false`。如果处理器已经确信本轮对所有中枢、所有收发方向都没有工作，可以覆盖此方法。例如，外部设备在关闭时调用 `setClean(true)`，恢复供电或配置变化时调用 `setClean(false)`。

```java
private volatile boolean clean;

public void setClean(boolean value) { clean = value; }

@Override
public boolean isClean() { return clean; }
```

- 标记由处理器维护。调度器在可运行的绑定上每轮检查一次，早于 `beginServerTick`。`STATIC` 也支持检查。返回 `true` 后，本轮跳过开始和结束回调、数值查询、配对、收发、充能和缺电告警。已有暂存量、绑定和优先级保留，不增加退避时间。下一轮重新检查。请在设备事件中解除标记，避免依赖已跳过的回调来唤醒设备。
- 一个映射入口返回 `true` 只停用该入口。共享后端返回 `true` 会跳过全部入口。物品每次绑定完成后检查，跳过时仍执行解绑。能力失效、重绑和资源释放照常处理。请在解绑时重置自有状态。
- 若判断依赖当前容量，物理后端可以实现 `IEnergyHandler.OnDemandCleanCheck`。调度器先处理生命周期和映射，在第一次需要读取时检查，可发生在预读中。同一账户跨网至多判断一次，已开始的回调仍配对结束。首次访问时存在已提取的暂存量，调度器会略过本轮的按需判断，优先分配这笔电。需要连暂存量一起冻结的处理器应使用普通的手动标记。映射入口与物品仍按普通时机检查。
- 洁净状态不会触发零额度退避。依靠容量来判断的设备可以在下一轮恢复，也可能比退避期间读取更频繁。建议复用同一轮的容量读数，实际变更前仍遵循设备的限额和并发规则。
- `isClean()` 必须只读，禁用模拟和真实收发。被列入并行白名单时，它与其他准备回调一样可能在工作线程执行。请仅在所有方向确实不可用时返回 `true`。储能设备充满后仍可能输出，放空后仍可能接收。机器判定抛出运行时异常时隔离本轮，下一轮可再次检查。

#### 绑定和生命周期

`bindingPolicy()` 必须返回稳定的 `api.HandlerBindingPolicy`。`DEFAULT` 适合角色固定、没有后端映射、无需逐 Tick 刷新和特殊配对的设备。`HandlerBindingPolicy.of(...)` 按顺序接受以下四个参数。

| 策略 | 取值和含义 |
|---|---|
| `TickLifecycle` | `STATIC`、`BEGIN_TICK`、`BEGIN_END_TICK`。最后一种在成功开始后由服务端主线程调用结束回调。节流中的机器可能跳过一轮。 |
| `RoleScope` | `FIXED`、`RUNTIME_DYNAMIC`、`ENDPOINT_DYNAMIC`。通过 `getType(m)` 返回当前角色 `SEND`、`RECEIVE`、`STORAGE` 或 `INVALID`。 |
| `MappingScope` | `NONE`、`RUNTIME_DYNAMIC`、`SHARED_BACKEND`。有映射的管理器实现现有 `MappedEnergyHandlerProvider` 契约。指向同一物理储能的入口必须返回同一个后端对象。 |
| `PairMatching` | 任一方要求 `REQUIRED` 时，双方的 `canExtract(other, m)` 和 `canReceive(other, m)` 都要放行。其他情况用 `NONE`。 |

通过 `bindBlockEntity(tile, sink)` 绑定，在 `unbindBlockEntity()` 中释放监听器和引用。`beginServerTick(epoch)` 返回 `UNCHANGED`、`STATE_CHANGED`、`RETRY_BINDING` 或 `SUSPEND_UNTIL_REBIND`。角色或映射变更时返回 `STATE_CHANGED`。需要成对结束的处理器在 `endServerTick(epoch)` 完成提交。

`api.HandlerInvalidationSink` 只对应一次绑定。调用 `invalidate()` 请求重试绑定，`backendChanged()` 请求刷新映射或角色，`suspendUntilRebind()` 暂停至外部重新绑定。允许从其他线程发出通知。服务端合并重复通知，忽略旧绑定代次的事件。

物品实现 `bindItem(stack, m)` 和 `unbindItem()`。同一物品堆在不同网格可能同时持有独立的中枢元数据，每次都要检查当前需求。解绑时释放物品和元数据，绑定失败也要允许清理。外部调用 `IEnergyHandler.release(stack, m)` 后，如果返回非空结果，需要在 `finally` 中调用 `unbindItem()`。

### IEnergyHandlerManager

在 Forge `init` 阶段调用 `API.registerEnergyHandler(new Manager())`。管理器按 `getPriority()` **从大到小**检查，同优先级保持注册顺序。玩家设置的机器优先级单独决定能源分配顺序。

| 方法 | 契约 |
|---|---|
| `isAvailable(TileEntity)`、`isAvailable(ItemStack)` | 探测设备或物品，不修改其状态。不支持的类型返回 false。 |
| `getEnergyHandlerClass()` | 声明完整实现生命周期和数值接口的处理器类。 |
| `newBlockEntityInstance()`、`newItemInstance()` | 为支持的类型返回独立、未绑定的实例。 |
| `getUnit()`、`getMultiplying()` | 显示单位和换算系数，默认分别为 `FE` 和 `1`。 |

#### 并行准备

世界、网格、背包和玩家 API 由游戏主线程调用。命中并行白名单的机器可能在工作线程刷新能力、重新选面、检查角色、确定数值类型和读取容量与限额。登记者负责确认完整调用链的线程安全。工作线程不能阻塞等待服务端主线程。实际能源收发、物品充能、拓扑变更和延迟结算都在服务端主线程执行。

在 `postInit` 锁定前注册规则。Java 和配置文件的规则合并，**任意黑名单命中均优先**。默认精确匹配运行时类，带 `Base` 的方法和配置后缀 `@base` 同时匹配子类或接口实现。两个名单初始为空，缺失或无法解析的配置项静默忽略。异常不会自动修改名单。

```java
API.registerParallelWhitelist(SafeTile.class);
API.registerParallelWhitelistBase(SafeFamily.class);
API.registerParallelBlacklist(UnsafeTile.class);
API.registerParallelBlacklistBase(UnsafeFamily.class);
```

请只登记已验证的类。共享后端的全部入口必须具备资格，归属不确定时保留在主线程。主线程先处理专属任务，再协助领取其余批次。自动模式根据实际耗时选择串行或并行。即使同一台机器始终在白名单内，不同轮次的准备回调也可能分配到不同线程，整批工作也可能只在主线程执行。调度器不会为计时重放回调。处理器不得依赖特定工作线程、参与线程数或同批其他回调的执行进度。详见[服务端能源准备配置](README_zh.md#服务端能源准备)。

### EnergyAmount

`api.EnergyAmount` 是可变数值。可表示时使用 long，超出范围后提升至 `BigInteger`。公开入口和 BIG 路径使用有界的线程本地缓存，普通 INT 和 LONG 收发直接使用原生数值。

| 用途 | 方法 |
|---|---|
| 获取或复制 | `obtain(long)`、`obtain(BigInteger)`、`obtain(String)`、`obtain(EnergyAmount)`、`copyFrom(other)` |
| 原地计算 | `add`、`subtract` 接受 long 或另一个数值。`multiply`、`divide` 还可接受 double。另有 `setZero()`、`min(other)`、`max(other)`。 |
| 判断 | `isInitialized()`、`isBig()`、`isZero()`、`isPositive()`、`isNegative()`、`compareTo(long)`、`compareTo(other)` |
| 转换 | `fitsLong()`、`asLongExact()`、`asLongClamped()`、`asBigInteger()`、`intValue()`、`longValue()`、`doubleValue()`、`toString()` |
| 释放 | 对自己持有的结果在 `finally` 中调用一次 `recycle()`。回收后停止使用，避免跨线程共享可变实例。 |

### EnergyAmounts

`com.circulation.circulation_networks.api.EnergyAmounts`

提供常用的不可变 `EnergyAmount` 常量，均为 `ConstantEnergyAmount` 实例。

| 常量         | 值                   | 说明       |
|------------|---------------------|----------|
| `ZERO`     | `0`                 | 零        |
| `ONE`      | `1`                 | 一        |
| `INT_MIN`  | `Integer.MIN_VALUE` | int 最小值  |
| `INT_MAX`  | `Integer.MAX_VALUE` | int 最大值  |
| `LONG_MAX` | `Long.MAX_VALUE`    | long 最大值 |
| `LONG_MIN` | `Long.MIN_VALUE`    | long 最小值 |

---

### ConstantEnergyAmount

`com.circulation.circulation_networks.api.ConstantEnergyAmount extends EnergyAmount`

不可变的 `EnergyAmount` 子类。所有修改操作（`add`、`subtract`、`multiply`、`divide`、`clear`、`setZero` 等）均抛出
`UnsupportedOperationException`。用于安全共享能量值常量。

---

## 中枢系统

### IHubPlugin

`com.circulation.circulation_networks.api.hub.IHubPlugin`

中枢插件接口，物品实现此接口以成为可插入中枢插件槽位的插件。

| 方法                | 返回类型                     | 说明           |
|-------------------|--------------------------|--------------|
| `getCapability()` | `HubPluginCapability<?>` | 返回此插件提供的能力标识 |
| `getHubModelLocation()` | `@Nullable ResourceLocation` | 可选中枢模型资源 |
| `getHubRotationPeriodTicks()` | `int` | 模型旋转周期，单位为 Tick |

`HubMetadata` 与 `HubPluginCapability<T>` 位于 `com.circulation.circulation_networks.api.hub`。通过 `hasKey(key)` 和 `get(key)` 读取当前中枢数据。键按对象身份匹配，插件与读取方应复用同一常量。缺少能力时 `get` 可返回 `null`。以下方法由能力键实现。

| 方法                                                 | 说明            |
|----------------------------------------------------|---------------|
| `abstract T newPluginData(ItemStack plugin)`       | 为插件物品创建新的数据实例 |
| `abstract void saveData(T data, ItemStack plugin)` | 将数据保存回插件物品    |

---

### IHubChannel

`com.circulation.circulation_networks.api.hub.IHubChannel`

中枢频道接口，管理跨网格的频道连接和权限。

> **唯一内部实现**：此接口只有 `HubChannel` 这一内部实现类，外部模组不应实现此接口，仅供查询和交互使用。

| 方法                                                | 返回类型                            | 说明          |
|---------------------------------------------------|---------------------------------|-------------|
| `getChannelId()`                                  | `UUID`                          | 频道唯一标识      |
| `getGrids()`                                      | `ReferenceSet<IGrid>`           | 活动网格的只读实时视图 |
| `getName()`                                       | `String`                        | 频道名称        |
| `setName(String)`                                 | `void`                          | 设置频道名称      |
| `getPermissionMode()`                             | `PermissionMode`                | 权限模式        |
| `setPermissionMode(PermissionMode)`               | `void`                          | 设置权限模式      |
| `getOwner()`                                      | `@Nullable UUID`                | 频道所有者       |
| `setOwner(@Nullable UUID)`                        | `void`                          | 设置所有者       |
| `getExplicitPermission(UUID)`                     | `@Nullable HubPermissionLevel`  | 获取指定玩家的显式权限 |
| `getExplicitPermissions()`                        | `Map<UUID, HubPermissionLevel>` | 获取所有显式权限    |
| `setExplicitPermission(UUID, HubPermissionLevel)` | `void`                          | 设置显式权限      |
| `removeExplicitPermission(UUID)`                  | `void`                          | 移除显式权限      |
| `getPermissionLevel(UUID)`                        | `HubPermissionLevel`            | 获取最终权限等级    |
| `canEditPermissions(UUID)`                        | `boolean`                       | 是否可编辑权限     |

---

### HubPermissionLevel

`com.circulation.circulation_networks.api.hub.HubPermissionLevel`（枚举）

中枢权限等级。

| 值        | 说明  |
|----------|-----|
| `NONE`   | 无权限 |
| `MEMBER` | 成员  |
| `ADMIN`  | 管理员 |
| `OWNER`  | 所有者 |

| 方法                     | 返回类型                        | 说明                |
|------------------------|-----------------------------|-------------------|
| `fromId(int)`          | `static HubPermissionLevel` | 从序号获取枚举值          |
| `getId()`              | `int`                       | 返回序号              |
| `canEditPermissions()` | `boolean`                   | 是否为 OWNER 或 ADMIN |

---

### PermissionMode

`com.circulation.circulation_networks.api.hub.PermissionMode`（枚举）

中枢权限模式，决定默认的访问策略。

| 值         | 说明          |
|-----------|-------------|
| `PUBLIC`  | 公开，任何玩家均可访问 |
| `TEAM`    | 团队，需要显式权限   |
| `PRIVATE` | 私密，仅所有者可访问  |

| 方法            | 返回类型                    | 说明       |
|---------------|-------------------------|----------|
| `fromId(int)` | `static PermissionMode` | 从序号获取枚举值 |
| `getId()`     | `int`                   | 返回序号     |

---

### ChargingDefinition

`com.circulation.circulation_networks.api.hub.ChargingDefinition`（枚举）

定义中枢充能可作用的玩家物品槽位类别。

| 值           | 说明                      |
|-------------|-------------------------|
| `INVENTORY` | 背包                      |
| `HOTBAR`    | 快捷栏                     |
| `MAIN_HAND` | 主手                      |
| `OFF_HAND`  | 副手                      |
| `ARMOR`     | 盔甲槽                     |
| `ACCESSORY` | 饰品栏（如 Baubles / Curios） |

---

### ChargingPreference

`com.circulation.circulation_networks.api.hub.ChargingPreference`

玩家充能偏好，使用位掩码存储各槽位的开关状态。

| 方法                                                                         | 返回类型                        | 说明                                                            |
|----------------------------------------------------------------------------|-----------------------------|---------------------------------------------------------------|
| `ChargingPreference(boolean, boolean, boolean, boolean, boolean, boolean)` | 构造器                         | 按 INVENTORY, HOTBAR, ACCESSORY, MAIN_HAND, OFF_HAND, ARMOR 顺序 |
| `ChargingPreference(byte)`                                                 | 构造器                         | 从原始位掩码构造                                                      |
| `defaultAll()`                                                             | `static ChargingPreference` | 所有槽位均启用                                                       |
| `deserialize(NBTTagCompound)`                                              | `static ChargingPreference` | 从 NBT 反序列化                                                    |
| `getPreference(ChargingDefinition)`                                        | `boolean`                   | 查询指定槽位是否启用                                                    |
| `setPreference(ChargingDefinition, boolean)`                               | `void`                      | 设置槽位开关                                                        |
| `setPrefs(byte)`                                                           | `void`                      | 直接设置原始位掩码                                                     |
| `toByte()`                                                                 | `byte`                      | 导出为原始位掩码                                                      |
| `serialize()`                                                              | `NBTTagCompound`            | 序列化为 NBT                                                      |

---

### 快照类

以下类用于 GUI 同步和网络传输，提供网格/频道/权限的快照数据。均支持 JSON 和二进制序列化。

**`ChannelSnapshotEntry`** — 频道快照条目（record）：

| 字段               | 类型                   | 说明        |
|------------------|----------------------|-----------|
| `id`             | `UUID`               | 频道 UUID   |
| `name`           | `String`             | 频道名称      |
| `permissionMode` | `PermissionMode`     | 权限模式      |
| `permission`     | `HubPermissionLevel` | 当前玩家的权限等级 |
| `connected`      | `boolean`            | 是否已连接     |

**`ChannelSnapshotList`** — 频道快照列表：

- `getEntries()` → `List<ChannelSnapshotEntry>`
- `toJson()` / `fromJson(String)` — JSON 序列化
- `toBytes()` / `fromBytes(byte[])` — 二进制序列化

**`NodeSnapshotEntry`** — 节点快照条目（record）：

| 字段            | 类型       | 说明         |
|---------------|----------|------------|
| `itemId`      | `String` | 节点物品注册表 ID |
| `x`, `y`, `z` | `int`    | 节点坐标       |
| `customName`  | `String` | 自定义名称      |

**`NodeSnapshotList`** — 节点快照列表：

- `getEntries()` → `List<NodeSnapshotEntry>`
- `fromGrid(IGrid)` — 从网格生成快照
- `toJson()` / `fromJson(String)` — JSON 序列化
- `toBytes()` / `fromBytes(byte[])` — 二进制序列化（使用 delta 编码压缩坐标）

**`PermissionSnapshotEntry`** — 权限快照条目（record）：

| 字段           | 类型                   | 说明      |
|--------------|----------------------|---------|
| `id`         | `UUID`               | 玩家 UUID |
| `name`       | `String`             | 玩家名称    |
| `permission` | `HubPermissionLevel` | 权限等级    |

**`PermissionSnapshotList`** — 权限快照列表：

- `getEntries()` → `List<PermissionSnapshotEntry>`
- `toJson()` / `fromJson(String)` — JSON 序列化
- `toBytes()` / `fromBytes(byte[])` — 二进制序列化

---

## Tick 接口

### ClientTickMachine

`com.circulation.circulation_networks.api.ClientTickMachine`

方块实体实现此接口以在客户端 tick 中接收更新。

```java
public interface ClientTickMachine {
    void clientUpdate();
}
```

### ServerTickMachine

`com.circulation.circulation_networks.api.ServerTickMachine`

方块实体实现此接口以在服务端 tick 中接收更新。

```java
public interface ServerTickMachine {
    void serverUpdate();
}
```

---

## 网格接口

### IGrid

`com.circulation.circulation_networks.api.IGrid`

网格（Grid）代表一组互相链接的节点所组成的连通子图。

> **唯一内部实现**：此接口只有 `Grid` 这一内部实现类，外部模组不应实现此接口，仅供查询使用。

| 方法                     | 返回类型                  | 说明                  |
|------------------------|-----------------------|---------------------|
| `getId()`              | `UUID`                | 网格唯一 ID             |
| `getNodes()`           | `ReferenceSet<INode>` | 网格中的所有节点            |
| `serialize()`          | `NBTTagCompound`      | 将网格序列化为 NBT         |
| `getHubNode()`         | `IHubNode`            | 网格的中枢节点（可能为 `null`） |
| `setHubNode(IHubNode)` | `void`                | 设置中枢节点              |
| `getSnapshotVersion()` | `long`                | 快照版本号，用于增量同步        |
| `markSnapshotDirty()`  | `void`                | 标记快照需要更新            |
| `getInteraction()` | `IInteraction` | 当前网格的已结算总量和调度时间 |
| `getMachineInteractions()` | `Long2ObjectMap<IInteraction>` | 按打包坐标索引的实时只读视图，包括本轮零流量的已连接机器 |

### IInteraction

公开统计使用 `api.IInteraction`。`IGrid` 不再公开参与者索引，`CFNBlockEntityEx` 不再暴露机器运行状态。网格的机器视图只记录通过该网格的流量。`API.getMachineInteraction(CFNBlockEntityEx)` 返回机器跨网格的总量，未注册时返回 `null`。用 `CFNBlockEntityEx.cfn_cast(tile)` 取得原方块实体的扩展视图。

统计按机器 Tick 结算，机器明细按需开启 100 Tick 的统计窗口。窗口外第一次读取可能为零。要获取完整一轮的结果，请在服务端主线程提交一次查询。回调在该轮结算后执行，届时应再次确认方块实体仍有效。

```java
CFNBlockEntityEx machine = CFNBlockEntityEx.cfn_cast(tile);
API.submitMachineInteractionQuery(() -> {
    if (machine.cfn_isRemoved()) return;
    IInteraction stats = API.getMachineInteraction(machine);
    if (stats != null) logger.info("input={} output={}", stats.getInputString(), stats.getOutputString());
});
```

`getInput()` 和 `getOutput()` 返回数值快照，用完调用 `recycle()`。仅展示时可直接读取 `getInputString()`、`getOutputString()` 和 `getInteractionTimeMicrosString()`。视图随游戏状态变化，请勿跨线程或跨世界保存。
