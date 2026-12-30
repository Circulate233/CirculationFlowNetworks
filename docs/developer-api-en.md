# Developer API

**English** | [中文](developer-api.md)

Circulation Flow Networks provides a complete API for integrating custom energy systems, extending node types, and
querying network state.

This guide targets Minecraft Forge 1.12.2. Build with the Gradle Wrapper at the repository root. Public contracts live in `com.circulation.circulation_networks.api` and its subpackages. Read or modify live world state on the corresponding game thread.

**Upgrading**  Recompile custom handlers using the [numeric migration guide](#numeric-migration). `HandlerBindingPolicy` and `HandlerInvalidationSink` moved to `api`. Hub data types moved to `api.hub`. Use [IInteraction](#iinteraction) for statistics.

---

## Contents

- [Quick Start](#quick-start)
- [API Class Overview](#api-class-overview)
    - [Node Queries](#node-queries)
    - [Energy Supply Nodes](#energy-supply-nodes)
    - [Hub Channels](#hub-channels)
    - [Energy Type Checks](#energy-type-checks)
    - [Registration](#registration)
- [Node Interfaces](#node-interfaces)
    - [INode](#inode)
    - [IMachineNode](#imachinenode)
    - [IEnergySupplyNode](#ienergysupplynode)
    - [IHubNode](#ihubnode)
    - [IChargingNode](#ichargingnode)
    - [NodeType\<N\>](#nodetypen)
    - [NodeContext](#nodecontext)
    - [NodeDeserializer](#nodedeserializer)
    - [NodeCreator](#nodecreator)
- [Block Entity Interfaces](#block-entity-interfaces)
    - [INodeBlockEntity](#inodeblockentity)
    - [IMachineNodeBlockEntity](#imachinenodeblockentity)
    - [IHubNodeBlockEntity](#ihubnodeblockentity)
    - [ICirculationShielderBlockEntity](#icirculationshielderblockentity)
- [Energy System](#energy-system)
    - [IEnergyHandler](#ienergyhandler)
        - [Numeric migration](#numeric-migration)
        - [Binding and lifetime](#binding-and-lifetime)
    - [IEnergyHandlerManager](#ienergyhandlermanager)
        - [Parallel preparation](#parallel-preparation)
    - [EnergyAmount](#energyamount)
    - [EnergyAmounts](#energyamounts)
    - [ConstantEnergyAmount](#constantenergyamount)
- [Hub System](#hub-system)
    - [IHubPlugin](#ihubplugin)
    - [IHubChannel](#ihubchannel)
    - [HubPermissionLevel](#hubpermissionlevel)
    - [PermissionMode](#permissionmode)
    - [ChargingDefinition](#chargingdefinition)
    - [ChargingPreference](#chargingpreference)
    - [Snapshot Classes](#snapshot-classes)
- [Tick Interfaces](#tick-interfaces)
    - [ClientTickMachine](#clienttickmachine)
    - [ServerTickMachine](#servertickmachine)
- [Grid Interface](#grid-interface)
    - [IGrid](#igrid)
    - [IInteraction](#iinteraction)

---

## Quick Start

```java
import com.circulation.circulation_networks.api.API;
import com.circulation.circulation_networks.api.IEnergyHandler;
import com.circulation.circulation_networks.api.IEnergyHandlerManager;
import com.circulation.circulation_networks.api.node.INode;
import it.unimi.dsi.fastutil.objects.ReferenceSet;

// Register a custom energy handler manager
// 1.12.2: call during init, before the postInit lock
API.registerEnergyHandler(myEnergyHandlerManager);

// Query the energy handler manager for a block entity
IEnergyHandlerManager mgr = API.getEnergyManager(tileEntity);

// Query the energy handler manager for an item stack
IEnergyHandlerManager itemMgr = API.getEnergyManager(itemStack);

// Check whether a block entity is a registered energy container
boolean isEnergy = API.isEnergyTileEntity(tileEntity);

// Get the node at a position
INode node = API.getNodeAt(world, pos);

// Get all active nodes
ReferenceSet<INode> allNodes = API.getAllNodes();
```

---

## API Class Overview

`com.circulation.circulation_networks.api.API` is the single public entry point. All methods are `static`, and their
names should not be renamed.

### Node Queries

| Signature                                                                                          | Description                                                                        |
|----------------------------------------------------------------------------------------------------|------------------------------------------------------------------------------------|
| `@Nullable INode getNodeAt(@NotNull World world, @NotNull BlockPos pos)`                           | Returns the node at the given position. Works even if the chunk is not loaded.     |
| `@NotNull ReferenceSet<INode> getAllNodes()`                                                       | Returns all currently active nodes.                                                |
| `@NotNull Collection<IGrid> getAllGrids()`                                                         | Returns all currently available grids.                                             |
| `@NotNull ReferenceSet<INode> getNodesCoveringPos(@NotNull World world, @NotNull BlockPos pos)`    | Returns all nodes whose link range covers the chunk containing the given position. |
| `@NotNull ReferenceSet<INode> getNodesCoveringChunk(@NotNull World world, int chunkX, int chunkZ)` | Returns all nodes whose link range covers the given chunk.                         |
| `@NotNull ReferenceSet<INode> getNodesInChunk(@NotNull World world, int chunkX, int chunkZ)`       | Returns all active nodes located in the given chunk.                               |

### Energy Supply Nodes

| Signature                                                                                                          | Description                                                                                                                    |
|--------------------------------------------------------------------------------------------------------------------|--------------------------------------------------------------------------------------------------------------------------------|
| `@NotNull ReferenceSet<IEnergySupplyNode> getEnergyNodes(@NotNull World world, @NotNull BlockPos pos)`             | Returns all energy supply nodes whose energy range covers the chunk containing the given position.                             |
| `@NotNull ReferenceSet<IEnergySupplyNode> getEnergyNodes(@NotNull World world, int chunkX, int chunkZ)`            | Returns all energy supply nodes whose energy range covers the given chunk.                                                     |
| `@Deprecated @NotNull ReferenceSet<IEnergySupplyNode> getEnergyNodes(@NotNull World world, @NotNull ChunkPos pos)` | Deprecated. Use the chunk-coordinate or `BlockPos` overload instead.                                                           |
| `@NotNull Set<CFNBlockEntityEx> getMachinesSuppliedBy(@NotNull IEnergySupplyNode node)`                                  | Returns all machines currently supplied by the given node. The result may include entities that also implement `IMachineNode`. |

### Hub Channels

| Signature                                                               | Description                                                                                                                  |
|-------------------------------------------------------------------------|------------------------------------------------------------------------------------------------------------------------------|
| `@NotNull ReferenceSet<IGrid> getChannelGrids(@NotNull UUID channelId)` | Returns a live view of active grids in the channel, or an empty set for an unknown channel. Treat this view as read-only. |

### Energy Type Checks

| Signature                                                                           | Description                                                                                                                                                   |
|-------------------------------------------------------------------------------------|---------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `boolean isEnergyBlacklisted(@NotNull TileEntity blockEntity)`                      | Checks whether a block entity is on the global energy blacklist. Blacklisted entities are never recognized as energy containers.                              |
| `boolean isSupplyBlacklisted(@NotNull TileEntity blockEntity)`                      | Checks whether a block entity is on the supply-node blacklist. Blacklisted entities can only be connected by specialized nodes that override `isBlacklisted`. |
| `boolean isEnergyItem(@NotNull ItemStack stack)`                                    | Checks whether an item stack is handled as an energy item by a registered manager.                                                                            |
| `boolean isEnergyTileEntity(@NotNull TileEntity blockEntity)`                       | Checks whether a block entity is handled as an energy container by a registered manager.                                                                      |
| `@Nullable IEnergyHandlerManager getEnergyManager(@NotNull TileEntity blockEntity)` | Returns the matching energy handler manager for a block entity, or `null` if none applies.                                                                    |
| `@Nullable IEnergyHandlerManager getEnergyManager(@NotNull ItemStack stack)`        | Returns the matching energy handler manager for an item stack, or `null` if none applies.                                                                     |

### Registration

| Signature                                                                                                                               | Description                                                                          |
|-----------------------------------------------------------------------------------------------------------------------------------------|--------------------------------------------------------------------------------------|
| `void registerEnergyHandler(IEnergyHandlerManager manager)` | Register during Forge `init`, before the `postInit` lock. |
| `registerParallelWhitelist(Class<?>)`, `registerParallelWhitelistBase(Class<?>)` | Allow an exact type or a type and its descendants to prepare in parallel. |
| `registerParallelBlacklist(Class<?>)`, `registerParallelBlacklistBase(Class<?>)` | Deny parallel preparation. These rules override all whitelist entries. |
| `void registerNodeType(@NotNull NodeType<? extends INode> nodeType, @NotNull NodeDeserializer function, @NotNull NodeCreator creator)` | Registers a custom node type together with its NBT deserializer and runtime creator. Node types that can be created in the world should provide a `NodeCreator`. |
| `void registerPocketNodeItem(@NotNull NodeType<? extends INode> nodeType, @NotNull Item item)`                                          | Registers the mapping from a node type to its pocket-node item. Only types that allow pocket-node form should register this mapping.                         |

---

## Node Interfaces

### INode

`com.circulation.circulation_networks.api.node.INode`

The base interface for all nodes. It defines node position, world, link range, neighbor management, and grid ownership.

| Method                            | Return Type            | Description                                                   |
|-----------------------------------|------------------------|---------------------------------------------------------------|
| `getPos()`                        | `@NotNull BlockPos`    | The node's block position.                                    |
| `getVec3d()`                      | `@NotNull Vec3d`       | The node's precise position vector.                           |
| `getWorld()`                      | `@NotNull World`       | The world the node belongs to.                                |
| `getDimensionId()`                | `int`                  | Default implementation: returns the dimension ID.             |
| `getSerializedDimensionKey()`     | `@NotNull String`      | Default implementation: returns the serialized dimension key. |
| `getNodeType()`                   | `@NotNull NodeType<?>` | The node type identifier.                                     |
| `getVisualId()`                   | `@NotNull String`      | The visual identifier, usually a registry ID.                 |
| `serialize()`                     | `NBTTagCompound`       | Serializes the node to NBT.                                   |
| `isActive()`                      | `boolean`              | Whether the node is active.                                   |
| `setActive(boolean)`              | `void`                 | Sets the active state.                                        |
| `getLinkScope()`                  | `double`               | The node's link range in blocks.                              |
| `getLinkScopeSq()`                | `double`               | The squared link range used for distance checks.              |
| `getNeighbors()`                  | `ReferenceSet<INode>`  | The currently linked neighbor nodes.                          |
| `addNeighbor(INode)`              | `void`                 | Adds a neighbor link.                                         |
| `removeNeighbor(INode)`           | `void`                 | Removes a neighbor link.                                      |
| `clearNeighbors()`                | `void`                 | Clears all neighbor links.                                    |
| `getGrid()`                       | `IGrid`                | The grid this node belongs to.                                |
| `setGrid(IGrid)`                  | `void`                 | Sets the grid ownership.                                      |
| `getCustomName()`                 | `@Nullable String`     | The node's custom name.                                       |
| `setCustomName(@Nullable String)` | `void`                 | Sets the custom name.                                         |
| `distanceSq(INode)`               | `double`               | Squared distance to another node.                             |
| `distanceSq(BlockPos)`            | `double`               | Squared distance to a block position.                         |
| `distanceSq(Vec3d)`               | `double`               | Squared distance to a vector position.                        |
| `linkScopeCheck(INode)`           | `LinkType`             | Evaluates the link relationship between two nodes.            |

**Internal enum `LinkType`**:

| Value        | Description                       |
|--------------|-----------------------------------|
| `DOUBLY`     | Both sides can connect.           |
| `A_TO_B`     | Only A can reach B.               |
| `B_TO_A`     | Only B can reach A.               |
| `DISCONNECT` | Neither side can reach the other. |

---

### IMachineNode

`com.circulation.circulation_networks.api.node.IMachineNode extends IEnergySupplyNode`

A machine node represents a node whose own block position is itself an energy-machine endpoint. It inherits the supply-node contract and expects the node's own block entity to expose the energy handler directly.

| Method      | Return Type                 | Description                                               |
|-------------|-----------------------------|-----------------------------------------------------------|
| `getType()` | `IEnergyHandler.EnergyType` | The node's energy type (`SEND`, `RECEIVE`, or `STORAGE`). |

These types should usually reject pocket-node form.

It inherits all methods from `IEnergySupplyNode` and `INode`.

---

### IEnergySupplyNode

`com.circulation.circulation_networks.api.node.IEnergySupplyNode extends INode`

Marks a node that can interact with nearby energy devices inside its energy range.

| Method                       | Return Type | Description                                                                         |
|------------------------------|-------------|-------------------------------------------------------------------------------------|
| `getEnergyScope()`           | `double`    | The energy detection range in blocks.                                               |
| `getEnergyScopeSq()`         | `double`    | The squared energy detection range.                                                 |
| `supplyScopeCheck(BlockPos)` | `boolean`   | Default implementation: checks whether a position is inside the energy range.       |
| `isBlacklisted(TileEntity)`  | `boolean`   | Default implementation: checks whether the block entity is on the supply blacklist. |

---

### IHubNode

`com.circulation.circulation_networks.api.node.IHubNode extends IEnergySupplyNode, IChargingNode`

The hub node interface. A network can have only one hub. Hubs provide both energy supply and player charging
capabilities.

> **Unique internal implementation**: this interface has only the internal `HubNode` implementation class. External mods
> should not implement it; use it for querying and interaction only.

| Method                                                | Return Type                     | Description                                                                     |
|-------------------------------------------------------|---------------------------------|---------------------------------------------------------------------------------|
| `getPermissionMode()`                                 | `PermissionMode`                | The permission mode (`PUBLIC`, `TEAM`, or `PRIVATE`).                           |
| `setPermissionMode(PermissionMode)`                   | `void`                          | Sets the permission mode.                                                       |
| `getPlugins()`                                        | `IItemHandler`                  | Returns the plugin inventory.                                                   |
| `getHubData()`                                        | `HubMetadata`                   | Returns the hub metadata container.                                             |
| `hasPluginCapability(HubPluginCapability<?>)`         | `boolean`                       | Default implementation: checks whether the hub has the given plugin capability. |
| `getPluginCapabilityData(HubPluginCapability<T>)`     | `T`                             | Default implementation: returns the plugin capability data.                     |
| `getChannelId()`                                      | `@NotNull UUID`                 | The channel UUID.                                                               |
| `setChannelId(@NotNull UUID)`                         | `void`                          | Sets the channel UUID.                                                          |
| `getChannelName()`                                    | `@NotNull String`               | The channel name.                                                               |
| `setChannelName(@NotNull String)`                     | `void`                          | Sets the channel name.                                                          |
| `getChargingPreference(UUID)`                         | `@NotNull ChargingPreference`   | Returns the charging preference for a player.                                   |
| `setChargingPreference(UUID, ChargingPreference)`     | `void`                          | Sets the charging preference for a player.                                      |
| `getChargingState(UUID, ChargingDefinition)`          | `boolean`                       | Returns whether a slot category is enabled for charging.                        |
| `setChargingState(UUID, ChargingDefinition, boolean)` | `void`                          | Sets whether a slot category is enabled for charging.                           |
| `getOwner()`                                          | `@Nullable UUID`                | The hub owner.                                                                  |
| `setOwner(@Nullable UUID)`                            | `void`                          | Sets the owner.                                                                 |
| `getExplicitPermission(UUID)`                         | `@Nullable HubPermissionLevel`  | Returns the explicit permission level for a player.                             |
| `getExplicitPermissions()`                            | `Map<UUID, HubPermissionLevel>` | Returns all explicit permissions.                                               |
| `setExplicitPermission(UUID, HubPermissionLevel)`     | `void`                          | Sets an explicit permission for a player.                                       |
| `removeExplicitPermission(UUID)`                      | `void`                          | Removes an explicit permission.                                                 |
| `getPermissionLevel(UUID)`                            | `HubPermissionLevel`            | Returns the final permission level for a player.                                |
| `canEditPermissions(UUID)`                            | `boolean`                       | Whether the player can edit permissions.                                        |
| `getPlayerPreferences()`                              | `Map<UUID, ChargingPreference>` | Returns all local player charging preferences (used when no channel is bound).  |

---

### IChargingNode

`com.circulation.circulation_networks.api.node.IChargingNode extends INode`

Marks a node that can charge player items in range.

| Method                         | Return Type | Description                                                                                  |
|--------------------------------|-------------|----------------------------------------------------------------------------------------------|
| `getChargingScope()`           | `double`    | The charging range in blocks.                                                                |
| `getChargingScopeSq()`         | `double`    | Default implementation: the squared charging range. Implementations should cache this value. |
| `chargingScopeCheck(BlockPos)` | `boolean`   | Default implementation: checks whether a position is inside the charging range.              |

---

### NodeType\<N\>

`com.circulation.circulation_networks.api.node.NodeType<N extends INode>`

Node type identifier interface used to register and distinguish node types.

| Method                  | Return Type         | Description                                                           |
|-------------------------|---------------------|-----------------------------------------------------------------------|
| `id()`                  | `@NotNull String`   | The unique node type identifier.                                      |
| `nodeClass()`           | `@NotNull Class<N>` | The node class.                                                       |
| `allowsPocketNode()`    | `boolean`           | Whether this type may exist in pocket-node form. Types such as `IMachineNode` should usually return `false`. |
| `fallbackVisualId()`    | `@NotNull String`   | The visual identifier used for pocket-node restore, client fallback display, and item fallback paths.        |
| `getId()`               | `@NotNull String`   | Default implementation: same as `id()`.                               |
| `getNodeClass()`        | `@NotNull Class<N>` | Default implementation: same as `nodeClass()`.                        |
| `getFallbackVisualId()` | `@NotNull String`   | Default implementation: same as `fallbackVisualId()`.                 |
| `matches(INode)`        | `boolean`           | Default implementation: checks whether the node belongs to this type. |
| `cast(INode)`           | `@NotNull N`        | Default implementation: casts the node to this type.                  |

### NodeContext

`com.circulation.circulation_networks.api.node.NodeContext`

Node creation context. Wraps the world, position, default name, and visual identifier needed to create a node.

| Method                                | Return Type          | Description                                                          |
|---------------------------------------|----------------------|----------------------------------------------------------------------|
| `fromWorld(World, BlockPos)`          | `static NodeContext` | Resolves the default name and visual ID from the world and position. |
| `of(World, BlockPos, String, String)` | `static NodeContext` | Creates a context with all fields provided manually.                 |
| `getWorld()`                          | `@NotNull World`     | Returns the world.                                                   |
| `getPos()`                            | `@NotNull BlockPos`  | Returns the position.                                                |
| `getDefaultName()`                    | `@NotNull String`    | Returns the default name, usually the block's localized name.        |
| `getVisualId()`                       | `@NotNull String`    | Returns the visual identifier, usually the block registry ID.        |

---

### NodeDeserializer

`com.circulation.circulation_networks.api.NodeDeserializer`

A functional interface extending `Function<NBTTagCompound, INode>` used to deserialize nodes from NBT.

Register it through `API.registerNodeType()`.

---

### NodeCreator

`com.circulation.circulation_networks.api.NodeCreator`

A functional interface extending `Function<NodeContext, INode>` used to create new node instances at runtime, such as block placement, block-entity binding, or pocket-node restore.

Register it through `API.registerNodeType()`. Node types that can be created or restored in the world should provide it.

---

## Block Entity Interfaces

### INodeBlockEntity

`com.circulation.circulation_networks.api.INodeBlockEntity`

The base interface for block entities that are linked to a node.

| Method             | Return Type | Description                                                               |
|--------------------|-------------|---------------------------------------------------------------------------|
| `getNode()`        | `INode`     | Returns the associated node.                                              |
| `getNodePos()`     | `BlockPos`  | Returns the node position.                                                |
| `getNodeWorld()`   | `World`     | Returns the world containing the node.                                    |
| `nodeValidate()`   | `void`      | Lifecycle callback when the node block entity is validated or loaded.     |
| `nodeInvalidate()` | `void`      | Lifecycle callback when the node block entity is invalidated or unloaded. |

---

### IMachineNodeBlockEntity

`com.circulation.circulation_networks.api.IMachineNodeBlockEntity extends INodeBlockEntity`

Block entity interface for machine nodes whose own block entity is the energy-machine endpoint represented by `IMachineNode`.

| Method               | Return Type      | Description                                                                                                 |
|----------------------|------------------|-------------------------------------------------------------------------------------------------------------|
| `getNode()`          | `IMachineNode`   | Returns the associated machine node with a more specific return type.                                       |
| `getEnergyHandler()` | `IEnergyHandler` | Return the same handler throughout the binding. Release its resources in `unbindBlockEntity()`. |

---

### IHubNodeBlockEntity

`com.circulation.circulation_networks.api.IHubNodeBlockEntity extends INodeBlockEntity`

Block entity interface for hub nodes.

| Method         | Return Type    | Description                                                       |
|----------------|----------------|-------------------------------------------------------------------|
| `getNode()`    | `IHubNode`     | Returns the associated hub node with a more specific return type. |
| `getPlugins()` | `IItemHandler` | Returns the hub's plugin inventory.                               |

---

### ICirculationShielderBlockEntity

`com.circulation.circulation_networks.api.ICirculationShielderBlockEntity`

Block entity interface for the Circulation Shielder. The shielder prevents nodes inside its range from linking
automatically.

| Method                 | Return Type | Description                                               |
|------------------------|-------------|-----------------------------------------------------------|
| `checkScope(BlockPos)` | `boolean`   | Checks whether a position is inside the shielder's range. |
| `isActive()`           | `boolean`   | Whether the shielder is active.                           |
| `getScope()`           | `int`       | The shielder's range in blocks.                           |
| `isShowingRange()`     | `boolean`   | Whether range visualization is enabled.                   |
| `getPos()`             | `BlockPos`  | The shielder's position.                                  |

---

## Energy System

### IEnergyHandler

For this Forge 1.12.2 branch, rebuild custom handlers against the new `IEnergyHandler` contract. The registry inspects the class returned by `getEnergyHandlerClass()` and reports missing concrete methods during registration. There is no automatic adapter for the previous numeric methods.

The [compiled generator, handler and manager example](../src/test/java/com/circulation/circulation_networks/registry/ExampleEnergyHandlerTest.java) shows how to choose a numeric type, skip a disabled generator and read the new device's flag after rebinding.

#### Numeric migration

Each family has four mandatory methods. In the table, `m` means a nullable `api.hub.HubMetadata`. The maximum and the return value have the type in the first column. All amounts use the network's FE unit.

| Type | Extraction limit | Input limit | Extract | Receive |
|---|---|---|---|---|
| `int` | `canExtractInt(m)` | `canReceiveInt(m)` | `extractInt(maximum, m)` | `receiveInt(maximum, m)` |
| `long` | `canExtractLong(m)` | `canReceiveLong(m)` | `extractLong(maximum, m)` | `receiveLong(maximum, m)` |
| `EnergyAmount` | `canExtractBig(m)` | `canReceiveBig(m)` | `extractBig(maximum, m)` | `receiveBig(maximum, m)` |

Replace `canExtractValue` and `canReceiveValue` with the limit columns. Replace `extractEnergy` and `receiveEnergy` with the two actual operations. Implement `getNumericType(m)` to select `EnergyNumericType.INT`, `LONG` or `BIG` at the first query of a round. Cover the largest budget and transfer possible during the round, including unit conversion. Fixed-width devices may always return the same type.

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

- The scheduler calls each endpoint in its own numeric family. A long source and int receiver use `extractLong` and `receiveInt` with a bounded offer. The same rule applies to all nine combinations.
- Return `true` from `hasReadOnlyLimits()` only when all numeric queries read storage, free capacity or rate limits without simulated transfers. They return nonnegative upper bounds. A lookahead result may go unused. Boolean pair checks evaluate compatibility only.
- The default is `false`. The scheduler then skips numeric limit queries and bounds actual requests by `EnergyUnknownLimit`, which defaults to 65,536 FE per physical account, direction and tick. This contract is independent of worker eligibility.
- Return the actual amount in `[0, maximum]`. Each positive amount reduces the budget by that amount. Ordinary routes can call the same endpoint again while both sides have a balance. A zero result or an exhausted budget closes that direction for the tick across all aliases and grids. A denied pairing leaves both directions available. Unaccepted energy remains with the source and counts toward its next offer.
- If your device limits total throughput per tick, account for the remaining allowance in both read-only bounds and actual transfers. Ordinary routes have no additional call count limit on positive transfers. With a 100 FE budget and a 35 FE limit per call, a device can receive 35, 35 and 30 FE in the same tick.
- Role discovery may simulate an uncertain direction at initialization and retry it after a delay. Regular transfers, charging and warnings must never simulate energy operations.
- Report the amount actually received even when a device requires a minimum packet size. After a small packet is refused, the scheduler can combine contributions in priority order into one real input on a later tick. The current limit still applies. Each source is debited in order for the amount accepted. Use explicit pair matching when the identity of the supplier matters.
- A shortage warning requires a positive remaining read-only limit after settlement. Return `false` from `hasUnmetReceiveDemand()` when the limit was estimated or the device has already been filled elsewhere. The default is `true`. The server calls it only for observed accounts. Its result affects warnings alone. The fallback allowance for handlers without read-only limits never triggers a warning.
- A BIG maximum is borrowed for the call. Never retain, modify or recycle it. Return an owned result or an immutable constant. The caller recycles mutable results.
- Shared backends receive one physical budget across all grids. Changes of numeric range preserve unspent reservations. Deferred receives are counted after physical commit, with any rejection returned to the sources in reverse credit order.
- FE uses INT. Ender IO uses its physical int transfer limit. MMCE selects INT or LONG. IC2 uses 4 FE per EU. Mekanism uses 2.5 J per FE. AE2 uses `PowerUnits` and chooses its range after conversion.

#### Marking a handler clean

`IEnergyHandler.isClean()` defaults to `false`. Standard FE always returns `false`. Override it when the handler knows there is no work in either direction for any of its hubs this round. For example, a device can call `setClean(true)` when disabled and `setClean(false)` when enabled or reconfigured.

```java
private volatile boolean clean;

public void setClean(boolean value) { clean = value; }

@Override
public boolean isClean() { return clean; }
```

- The handler owns the flag. The scheduler checks each eligible binding once before `beginServerTick`, including `STATIC` handlers. A true result skips both tick callbacks, numeric selection, limits, pairing, transfers, charging and warnings. The binding, priority and credits survive without increasing backoff. The scheduler checks again next tick. Clear the flag from a device event that can run even while tick callbacks are skipped.
- A mapped endpoint can skip just its own routes. A shared backend can skip all aliases. Item checks follow each bind and still allow unbinding. Invalidation, rebinding and cleanup continue. Reset any flag belonging to the old binding on unbind.
- If the decision requires live capacity, a physical backend can implement `IEnergyHandler.OnDemandCleanCheck`. Structural refresh and mapping run first. The check runs at most once per account on first use across all grids, possibly during lookahead. A successful begin still has its matching end. If the account holds withdrawn energy at first use, the scheduler omits the on-demand check for that round and delivers the balance first. Use the ordinary early flag if those credits must also stay frozen. Mapped endpoints and items retain the ordinary check timing.
- A clean result does not trigger zero-budget backoff. A device that relies on live capacity can resume next round, which may cost more reads than polling with backoff. Reuse capacity readings within the round and honor the device's limits and concurrency rules at the time of the actual transfer.
- Keep `isClean()` read-only and avoid simulated or actual transfers. It may run on a worker for eligible machines. Both directions must be idle. Full storage may still supply energy and empty storage may accept it. A runtime exception in the machine check skips the current round and allows a fresh check next tick.

#### Binding and lifetime

Implement `bindingPolicy()` with a stable `api.HandlerBindingPolicy` value. `DEFAULT` specifies a fixed role, no mapping, no per-tick refresh and no pair restriction. `HandlerBindingPolicy.of(...)` accepts the following dimensions in order.

| Policy | Values and meaning |
|---|---|
| `TickLifecycle` | `STATIC`, `BEGIN_TICK`, `BEGIN_END_TICK`. The last one pairs successful begins with an end on the server thread. Throttled machines can skip rounds. |
| `RoleScope` | `FIXED`, `RUNTIME_DYNAMIC`, `ENDPOINT_DYNAMIC`. Report the current `SEND`, `RECEIVE`, `STORAGE` or `INVALID` role from `getType(m)`. |
| `MappingScope` | `NONE`, `RUNTIME_DYNAMIC`, `SHARED_BACKEND`. Mapped managers provide the existing `MappedEnergyHandlerProvider` contract. Use the same backend object for all aliases of one physical store. |
| `PairMatching` | With `REQUIRED` on either side, both `canExtract(other, m)` and `canReceive(other, m)` must allow the pair. Use `NONE` otherwise. |

`bindBlockEntity(tile, sink)` establishes a binding. Release listeners and references in `unbindBlockEntity()`. `beginServerTick(epoch)` returns `UNCHANGED`, `STATE_CHANGED`, `RETRY_BINDING` or `SUSPEND_UNTIL_REBIND`. A changed role or mapping needs `STATE_CHANGED`. Complete any paired work in `endServerTick(epoch)`.

The `api.HandlerInvalidationSink` belongs to a single binding generation. Call `invalidate()` for a retry, `backendChanged()` to refresh a mapping or role, and `suspendUntilRebind()` to wait for an external rebind. Notifications may arrive on other threads. The server coalesces repeated signals and ignores expired generations.

For items, implement `bindItem(stack, m)` and `unbindItem()`. Multiple grids can bind the same stack with different metadata. Check its live demand. Release the stack and metadata on unbind, including after failed setup. External callers of `IEnergyHandler.release(stack, m)` must unbind any non-null result in `finally`.

### IEnergyHandlerManager

Register with `API.registerEnergyHandler(new Manager())` during Forge `init`. The manager with the **highest** `getPriority()` is checked first. Equal priorities retain registration order. This is independent of player-configured machine priority.

| Method | Contract |
|---|---|
| `isAvailable(TileEntity)`, `isAvailable(ItemStack)` | Probe the device or stack without changing it. Return false for unsupported forms. |
| `getEnergyHandlerClass()` | Declare the concrete handler implementing all lifecycle and numeric methods. |
| `newBlockEntityInstance()`, `newItemInstance()` | Return independent, unbound instances for supported forms. |
| `getUnit()`, `getMultiplying()` | Display unit and conversion factor. Defaults are `FE` and `1`. |

#### Parallel preparation

World, grid, inventory and player API calls belong on the game thread. A whitelisted tile may run its refresh, role checks, numeric selection, capability and face discovery, and read-only limits on a worker. The rule author must verify the entire call chain. Avoid blocking on the server from a worker. Actual transfers, item charging, callbacks that mutate topology and deferred settlement stay on the server thread.

Register rules before `postInit`. Java and configuration entries merge. **Any matching blacklist rule wins**. Exact entries match the runtime class. A `Base` registration or the configuration suffix `@base` also matches subclasses and interface implementations. Both lists start empty. Unresolvable configuration entries are ignored silently. There is no automatic blacklist update.

```java
API.registerParallelWhitelist(SafeTile.class);
API.registerParallelWhitelistBase(SafeFamily.class);
API.registerParallelBlacklist(UnsafeTile.class);
API.registerParallelBlacklistBase(UnsafeFamily.class);
```

Only include verified classes. All aliases must qualify before a shared store is eligible. Unknown ownership stays on the server. The main thread completes server-only work before helping with eligible batches. Automatic mode compares actual serial and parallel execution times. A whitelisted machine can run on different threads across ticks, and the server may handle a whole phase alone. The scheduler never replays callbacks for timing. Handlers must not depend on a particular worker, a fixed thread count or the progress of another callback in the same phase. See [server configuration](../README.md#server-energy-preparation).

### EnergyAmount

`api.EnergyAmount` is mutable. It uses a long while possible and promotes to `BigInteger` on overflow. The public and BIG paths use a bounded per-thread cache. Regular INT and LONG transfers use primitive values.

| Operation | Methods |
|---|---|
| Obtain or copy | `obtain(long)`, `obtain(BigInteger)`, `obtain(String)`, `obtain(EnergyAmount)`, `copyFrom(other)` |
| Update in place | `add`, `subtract` with a long or amount. `multiply`, `divide` also accept a double. `setZero()`, `min(other)`, `max(other)` |
| Inspect | `isInitialized()`, `isBig()`, `isZero()`, `isPositive()`, `isNegative()`, `compareTo(long)`, `compareTo(other)` |
| Convert | `fitsLong()`, `asLongExact()`, `asLongClamped()`, `asBigInteger()`, `intValue()`, `longValue()`, `doubleValue()`, `toString()` |
| Release | Call `recycle()` once on an owned result in `finally`. Do not use it again or share a mutable instance across threads. |

### EnergyAmounts

`com.circulation.circulation_networks.api.EnergyAmounts`

Common immutable `EnergyAmount` constants, all backed by `ConstantEnergyAmount`.

| Constant   | Value               | Description        |
|------------|---------------------|--------------------|
| `ZERO`     | `0`                 | Zero               |
| `ONE`      | `1`                 | One                |
| `INT_MIN`  | `Integer.MIN_VALUE` | Minimum int value  |
| `INT_MAX`  | `Integer.MAX_VALUE` | Maximum int value  |
| `LONG_MAX` | `Long.MAX_VALUE`    | Maximum long value |
| `LONG_MIN` | `Long.MIN_VALUE`    | Minimum long value |

---

### ConstantEnergyAmount

`com.circulation.circulation_networks.api.ConstantEnergyAmount extends EnergyAmount`

An immutable `EnergyAmount` subclass. All mutation methods (`add`, `subtract`, `multiply`, `divide`, `clear`,
`setZero`, etc.) throw `UnsupportedOperationException`. Use it for safely shared energy constants.

---

## Hub System

### IHubPlugin

`com.circulation.circulation_networks.api.hub.IHubPlugin`

Hub plugin interface. Items implement this interface to become plugins that can be inserted into hub plugin slots.

| Method            | Return Type              | Description                                               |
|-------------------|--------------------------|-----------------------------------------------------------|
| `getCapability()` | `HubPluginCapability<?>` | Returns the capability identifier provided by the plugin. |
| `getHubModelLocation()` | `@Nullable ResourceLocation` | Optional hub model resource |
| `getHubRotationPeriodTicks()` | `int` | Rotation period in ticks |

`HubMetadata` and `HubPluginCapability<T>` live in `com.circulation.circulation_networks.api.hub`. Read the current data through `hasKey(key)` and `get(key)`. Keys use object identity. Share the same constant between the plugin and its readers. Missing capabilities can return `null`. Implement the following methods on the capability key.

| Method                                             | Description                                      |
|----------------------------------------------------|--------------------------------------------------|
| `abstract T newPluginData(ItemStack plugin)`       | Creates a new data instance for the plugin item. |
| `abstract void saveData(T data, ItemStack plugin)` | Saves data back into the plugin item.            |

---

### IHubChannel

`com.circulation.circulation_networks.api.hub.IHubChannel`

Hub channel interface for cross-grid channel connections and permission management.

> **Unique internal implementation**: this interface has only the internal `HubChannel` implementation class. External
> mods should not implement it; use it for querying and interaction only.

| Method                                            | Return Type                     | Description                              |
|---------------------------------------------------|---------------------------------|------------------------------------------|
| `getChannelId()`                                  | `UUID`                          | The unique channel identifier.           |
| `getGrids()`                                      | `ReferenceSet<IGrid>`           | Read-only live view of active grids. |
| `getName()`                                       | `String`                        | The channel name.                        |
| `setName(String)`                                 | `void`                          | Sets the channel name.                   |
| `getPermissionMode()`                             | `PermissionMode`                | The permission mode.                     |
| `setPermissionMode(PermissionMode)`               | `void`                          | Sets the permission mode.                |
| `getOwner()`                                      | `@Nullable UUID`                | The channel owner.                       |
| `setOwner(@Nullable UUID)`                        | `void`                          | Sets the owner.                          |
| `getExplicitPermission(UUID)`                     | `@Nullable HubPermissionLevel`  | Returns a player's explicit permission.  |
| `getExplicitPermissions()`                        | `Map<UUID, HubPermissionLevel>` | Returns all explicit permissions.        |
| `setExplicitPermission(UUID, HubPermissionLevel)` | `void`                          | Sets an explicit permission.             |
| `removeExplicitPermission(UUID)`                  | `void`                          | Removes an explicit permission.          |
| `getPermissionLevel(UUID)`                        | `HubPermissionLevel`            | Returns the final permission level.      |
| `canEditPermissions(UUID)`                        | `boolean`                       | Whether the player can edit permissions. |

---

### HubPermissionLevel

`com.circulation.circulation_networks.api.hub.HubPermissionLevel` (enum)

Hub permission levels.

| Value    | Description   |
|----------|---------------|
| `NONE`   | No permission |
| `MEMBER` | Member        |
| `ADMIN`  | Administrator |
| `OWNER`  | Owner         |

| Method                 | Return Type                 | Description                                      |
|------------------------|-----------------------------|--------------------------------------------------|
| `fromId(int)`          | `static HubPermissionLevel` | Returns the enum value by ordinal.               |
| `getId()`              | `int`                       | Returns the ordinal.                             |
| `canEditPermissions()` | `boolean`                   | Returns whether the level is `OWNER` or `ADMIN`. |

---

### PermissionMode

`com.circulation.circulation_networks.api.hub.PermissionMode` (enum)

Hub permission mode that defines the default access policy.

| Value     | Description                              |
|-----------|------------------------------------------|
| `PUBLIC`  | Public, accessible by everyone           |
| `TEAM`    | Team-based, requires explicit permission |
| `PRIVATE` | Private, owner only                      |

| Method        | Return Type             | Description                        |
|---------------|-------------------------|------------------------------------|
| `fromId(int)` | `static PermissionMode` | Returns the enum value by ordinal. |
| `getId()`     | `int`                   | Returns the ordinal.               |

---

### ChargingDefinition

`com.circulation.circulation_networks.api.hub.ChargingDefinition` (enum)

Defines the player inventory slot categories that hub charging can target.

| Value       | Description                                    |
|-------------|------------------------------------------------|
| `INVENTORY` | Inventory                                      |
| `HOTBAR`    | Hotbar                                         |
| `MAIN_HAND` | Main hand                                      |
| `OFF_HAND`  | Off hand                                       |
| `ARMOR`     | Armor slots                                    |
| `ACCESSORY` | Accessory slots (for example Baubles / Curios) |

---

### ChargingPreference

`com.circulation.circulation_networks.api.hub.ChargingPreference`

Player charging preference stored as a bit mask.

| Method                                                                     | Return Type                 | Description                                                                             |
|----------------------------------------------------------------------------|-----------------------------|-----------------------------------------------------------------------------------------|
| `ChargingPreference(boolean, boolean, boolean, boolean, boolean, boolean)` | Constructor                 | Creates a preference in INVENTORY, HOTBAR, ACCESSORY, MAIN_HAND, OFF_HAND, ARMOR order. |
| `ChargingPreference(byte)`                                                 | Constructor                 | Creates a preference from a raw bit mask.                                               |
| `defaultAll()`                                                             | `static ChargingPreference` | Enables every slot.                                                                     |
| `deserialize(NBTTagCompound)`                                              | `static ChargingPreference` | Deserializes from NBT.                                                                  |
| `getPreference(ChargingDefinition)`                                        | `boolean`                   | Checks whether a slot category is enabled.                                              |
| `setPreference(ChargingDefinition, boolean)`                               | `void`                      | Enables or disables a slot category.                                                    |
| `setPrefs(byte)`                                                           | `void`                      | Sets the raw bit mask directly.                                                         |
| `toByte()`                                                                 | `byte`                      | Exports the raw bit mask.                                                               |
| `serialize()`                                                              | `NBTTagCompound`            | Serializes to NBT.                                                                      |

---

### Snapshot Classes

The following classes are used for GUI synchronization and network transfer. They support JSON and binary serialization.

**`ChannelSnapshotEntry`** — channel snapshot record:

| Field            | Type                 | Description                       |
|------------------|----------------------|-----------------------------------|
| `id`             | `UUID`               | Channel UUID                      |
| `name`           | `String`             | Channel name                      |
| `permissionMode` | `PermissionMode`     | Permission mode                   |
| `permission`     | `HubPermissionLevel` | Current player's permission level |
| `connected`      | `boolean`            | Whether the channel is connected  |

**`ChannelSnapshotList`** — channel snapshot list:

- `getEntries()` → `List<ChannelSnapshotEntry>`
- `toJson()` / `fromJson(String)` — JSON serialization
- `toBytes()` / `fromBytes(byte[])` — binary serialization

**`NodeSnapshotEntry`** — node snapshot record:

| Field         | Type     | Description           |
|---------------|----------|-----------------------|
| `itemId`      | `String` | Node item registry ID |
| `x`, `y`, `z` | `int`    | Node coordinates      |
| `customName`  | `String` | Custom name           |

**`NodeSnapshotList`** — node snapshot list:

- `getEntries()` → `List<NodeSnapshotEntry>`
- `fromGrid(IGrid)` — builds a snapshot from a grid
- `toJson()` / `fromJson(String)` — JSON serialization
- `toBytes()` / `fromBytes(byte[])` — binary serialization with delta-encoded coordinates

**`PermissionSnapshotEntry`** — permission snapshot record:

| Field        | Type                 | Description      |
|--------------|----------------------|------------------|
| `id`         | `UUID`               | Player UUID      |
| `name`       | `String`             | Player name      |
| `permission` | `HubPermissionLevel` | Permission level |

**`PermissionSnapshotList`** — permission snapshot list:

- `getEntries()` → `List<PermissionSnapshotEntry>`
- `toJson()` / `fromJson(String)` — JSON serialization
- `toBytes()` / `fromBytes(byte[])` — binary serialization

---

## Tick Interfaces

### ClientTickMachine

`com.circulation.circulation_networks.api.ClientTickMachine`

Block entities implement this interface to receive updates during client ticks.

```java
public interface ClientTickMachine {
    void clientUpdate();
}
```

### ServerTickMachine

`com.circulation.circulation_networks.api.ServerTickMachine`

Block entities implement this interface to receive updates during server ticks.

```java
public interface ServerTickMachine {
    void serverUpdate();
}
```

---

## Grid Interface

### IGrid

`com.circulation.circulation_networks.api.IGrid`

A grid represents a connected subgraph formed by a set of linked nodes.

> **Unique internal implementation**: this interface has only the internal `Grid` implementation class. External mods
> should not implement it; use it for querying only.

| Method                 | Return Type           | Description                                            |
|------------------------|-----------------------|--------------------------------------------------------|
| `getId()`              | `UUID`                | The grid's unique ID.                                  |
| `getNodes()`           | `ReferenceSet<INode>` | All nodes in the grid.                                 |
| `serialize()`          | `NBTTagCompound`      | Serializes the grid to NBT.                            |
| `getHubNode()`         | `IHubNode`            | The grid's hub node, or `null` if absent.              |
| `setHubNode(IHubNode)` | `void`                | Sets the hub node.                                     |
| `getSnapshotVersion()` | `long`                | Snapshot version used for incremental synchronization. |
| `markSnapshotDirty()`  | `void`                | Marks the snapshot as needing an update.               |
| `getInteraction()` | `IInteraction` | Settled grid totals and scheduling time |
| `getMachineInteractions()` | `Long2ObjectMap<IInteraction>` | Read-only live view keyed by packed positions, including linked machines with zero flow |

### IInteraction

Use `api.IInteraction` for statistics. The participant index has been removed from `IGrid`. The tile extension `CFNBlockEntityEx` no longer exposes runtime state. The grid view counts only flows settled through that grid. `API.getMachineInteraction(CFNBlockEntityEx)` aggregates across grids and returns `null` when no machine is registered. `CFNBlockEntityEx.cfn_cast(tile)` returns the extension view of the same tile.

Machine detail accounting is demand-driven with a 100-tick window. The first read outside that window can report zero. To observe a fully accounted tick, submit a one-shot query on the server thread. Its callback runs after settlement. Recheck the tile in the callback.

```java
CFNBlockEntityEx machine = CFNBlockEntityEx.cfn_cast(tile);
API.submitMachineInteractionQuery(() -> {
    if (machine.cfn_isRemoved()) return;
    IInteraction stats = API.getMachineInteraction(machine);
    if (stats != null) logger.info("input={} output={}", stats.getInputString(), stats.getOutputString());
});
```

Recycle snapshots returned by `getInput()` and `getOutput()`. For display, use `getInputString()`, `getOutputString()` and `getInteractionTimeMicrosString()`. The live views follow world state. Keep them on the server thread and within the current session.
