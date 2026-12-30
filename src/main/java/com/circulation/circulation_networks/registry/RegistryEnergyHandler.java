package com.circulation.circulation_networks.registry;

import com.circulation.circulation_networks.api.node.IMachineNode;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import it.unimi.dsi.fastutil.objects.ReferenceOpenHashSet;
import it.unimi.dsi.fastutil.objects.ReferenceSet;
import com.circulation.circulation_networks.api.IEnergyHandler;
import com.circulation.circulation_networks.api.IEnergyHandlerManager;
import com.circulation.circulation_networks.api.IMachineNodeBlockEntity;
import com.circulation.circulation_networks.CFNConfig;
import com.circulation.circulation_networks.CirculationFlowNetworks;

import com.github.bsideup.jabel.Desugar;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;
import org.jetbrains.annotations.Nullable;

import org.jetbrains.annotations.NotNull;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

@SuppressWarnings("unused")
public final class RegistryEnergyHandler {

    private static Class<?>[] registeredBlackClassArray;
    private static Class<?>[] registeredSupplyBlackClassArray;
    private static Class<?>[] configuredBlackClassRules;
    private static Class<?>[] configuredSupplyBlackClassRules;
    private static Pair[] managerUnit;
    private static String[] blackPrefixArray;
    private static String[] supplyPrefixArray;
    private static List<IEnergyHandlerManager> list = new ObjectArrayList<>();
    private static IEnergyHandlerManager[] managerArray = new IEnergyHandlerManager[0];
    private static volatile boolean locked;
    private static final Map<Class<?>, Boolean> blackClassCache = new ConcurrentHashMap<>();
    private static final Map<Class<?>, Boolean> supplyBlackClassCache = new ConcurrentHashMap<>();
    private static final EnergyParallelRules parallelRules = new EnergyParallelRules();
    private static final ClassValue<AtomicLong> nextItemProbeWarning = new ClassValue<AtomicLong>() {
        @Override protected AtomicLong computeValue(Class<?> type) {
            return new AtomicLong(System.nanoTime());
        }
    };

    private static ReferenceSet<Class<?>> registeredBlackClasses = new ReferenceOpenHashSet<>();
    private static ReferenceSet<Class<?>> registeredSupplyBlackClasses = new ReferenceOpenHashSet<>();
    private static ReferenceSet<Pair> referenceSet = new ReferenceOpenHashSet<>();

    public static Pair getPair(int o) {
        return managerUnit[Math.floorMod(o, managerUnit.length)];
    }

    /**
     * Registers an energy handler manager. Must be called before {@link #lock()}.
     */
    public static void registerEnergyHandler(IEnergyHandlerManager manager) {
        if (locked) {
            throw new IllegalStateException("Energy handler registry is already locked");
        }
        validateEnergyHandlerClass(manager.getEnergyHandlerClass());
        list.add(manager);
        list.sort(Comparator.reverseOrder());
        referenceSet.add(new Pair(manager.getMultiplying(), manager.getUnit(), manager.getPriority()));
    }

    static void validateEnergyHandlerClass(@Nullable Class<?> handlerClass) {
        if (handlerClass == null || !IEnergyHandler.class.isAssignableFrom(handlerClass)) {
            throw new IllegalArgumentException("Energy handler manager must declare an IEnergyHandler class. "
                + "Update the energy integration to the current CFN API.");
        }
        final Method[] methods;
        try {
            methods = handlerClass.getMethods();
        } catch (LinkageError error) {
            throw new IllegalArgumentException("Cannot inspect energy handler " + handlerClass.getName()
                + ". Update the energy integration to the current CFN API.", error);
        }
        ObjectArrayList<String> missing = new ObjectArrayList<>();
        for (Method required : IEnergyHandler.class.getMethods()) {
            if (!Modifier.isAbstract(required.getModifiers())) continue;
            boolean implemented = false;
            for (Method actual : methods) {
                int modifiers = actual.getModifiers();
                if (!Modifier.isAbstract(modifiers) && !Modifier.isStatic(modifiers)
                    && actual.getName().equals(required.getName())
                    && actual.getReturnType() == required.getReturnType()
                    && Arrays.equals(actual.getParameterTypes(), required.getParameterTypes())) {
                    implemented = true;
                    break;
                }
            }
            if (!implemented) {
                missing.add(required.toString());
            }
        }
        if (!missing.isEmpty()) {
            throw new IllegalArgumentException("Energy handler " + handlerClass.getName()
                + " is missing concrete implementations of " + String.join(", ", missing)
                + ". Update the energy integration to the current CFN API.");
        }
    }

    /**
     * Registers an exact runtime tile entity class to be excluded from automatic energy network integration.
     * Subclasses are not excluded.
     * Node-based tile entities (implementing {@link IMachineNode}) are automatically blacklisted
     * and do not need to be registered here.
     * Must be called before {@link #lock()}.
     *
     * @param clazz the tile entity class to blacklist from energy handling
     */
    public static void registerBlackClass(Class<?> clazz) {
        if (locked) {
            throw new IllegalStateException("Energy handler registry is already locked");
        }
        registeredBlackClasses.add(Objects.requireNonNull(clazz, "clazz"));
    }

    /**
     * Registers an exact runtime tile entity class to be excluded from energy supply operations.
     * Subclasses are not excluded.
     * Must be called before {@link #lock()}.
     *
     * @param clazz the tile entity class to blacklist from energy supply
     */
    public static void registerSupplyBlackClass(Class<?> clazz) {
        if (locked) {
            throw new IllegalStateException("Energy handler registry is already locked");
        }
        registeredSupplyBlackClasses.add(Objects.requireNonNull(clazz, "clazz"));
    }

    public static void registerParallelWhitelist(Class<?> type) {
        parallelRules.registerWhitelist(type, false);
    }

    public static void registerParallelWhitelistBase(Class<?> type) {
        parallelRules.registerWhitelist(type, true);
    }

    public static void registerParallelBlacklist(Class<?> type) {
        parallelRules.registerBlacklist(type, false);
    }

    public static void registerParallelBlacklistBase(Class<?> type) {
        parallelRules.registerBlacklist(type, true);
    }

    public static boolean isLocked() {
        return locked;
    }

    public static boolean isParallelAllowed(Class<?> type) {
        return parallelRules.isAllowed(type);
    }

    public static boolean isBlack(TileEntity blockEntity) {
        if (blockEntity instanceof IMachineNodeBlockEntity) return true;
        return blackClassCache.computeIfAbsent(blockEntity.getClass(), (Class<?> clazz) ->
            matchesExactClass(clazz, registeredBlackClassArray)
                || matchesConfiguredClassRule(clazz, configuredBlackClassRules, blackPrefixArray));
    }

    public static boolean isSupplyBlack(TileEntity blockEntity) {
        return supplyBlackClassCache.computeIfAbsent(blockEntity.getClass(), (Class<?> clazz) ->
            matchesExactClass(clazz, registeredSupplyBlackClassArray)
                || matchesConfiguredClassRule(clazz, configuredSupplyBlackClassRules, supplyPrefixArray));
    }

    public static boolean isEnergyItemStack(ItemStack stack) {
        return stack != null && !stack.isEmpty() && getEnergyManager(stack) != null;
    }

    public static boolean isEnergyTileEntity(TileEntity tile) {
        if (locked) {
            for (IEnergyHandlerManager manager : managerArray) {
                if (isAvailable(manager, tile)) return true;
            }
        } else {
            for (IEnergyHandlerManager manager : list) {
                if (isAvailable(manager, tile)) return true;
            }
        }
        return false;
    }

    public static @Nullable IEnergyHandlerManager getEnergyManager(TileEntity tile) {
        if (locked) {
            return selectEnergyManagerExcluding(tile, managerArray, null);
        }
        return selectEnergyManagerExcluding(tile, list.toArray(new IEnergyHandlerManager[0]), null);
    }

    public static @Nullable IEnergyHandlerManager getEnergyManagerExcluding(
        TileEntity tile,
        IEnergyHandlerManager excluded) {
        if (locked) {
            return selectEnergyManagerExcluding(tile, managerArray, excluded);
        }
        return selectEnergyManagerExcluding(tile, list.toArray(new IEnergyHandlerManager[0]), excluded);
    }

    static @Nullable IEnergyHandlerManager selectEnergyManagerExcluding(
        TileEntity tile,
        IEnergyHandlerManager[] managers,
        @Nullable IEnergyHandlerManager excluded) {
        for (IEnergyHandlerManager manager : managers) {
            if (manager != excluded && isAvailable(manager, tile)) {
                return manager;
            }
        }
        return null;
    }

    private static boolean isAvailable(IEnergyHandlerManager manager, TileEntity tile) {
        try {
            return manager.isAvailable(tile);
        } catch (RuntimeException exception) {
            CirculationFlowNetworks.LOGGER.warn("Energy manager {} could not probe {}; trying other integrations",
                manager.getClass().getName(), tile.getClass().getName(), exception);
            return false;
        }
    }

    public static @Nullable IEnergyHandlerManager getEnergyManager(ItemStack stack) {
        return selectItemManager(stack, locked ? managerArray : list.toArray(new IEnergyHandlerManager[0]));
    }

    static @Nullable IEnergyHandlerManager selectItemManager(ItemStack stack, IEnergyHandlerManager[] managers) {
        for (IEnergyHandlerManager manager : managers) {
            try {
                if (manager.isAvailable(stack)) return manager;
            } catch (RuntimeException failure) {
                // Multiple players and grids can probe a broken integration every tick. Limit only warnings.
                AtomicLong deadline = nextItemProbeWarning.get(manager.getClass());
                long now = System.nanoTime(), previous = deadline.get();
                if (now - previous >= 0 && deadline.compareAndSet(previous, now + 10_000_000_000L)) {
                    CirculationFlowNetworks.LOGGER.warn("Energy manager {} failed to probe a charging item",
                        manager.getClass().getName(), failure);
                }
            }
        }
        return null;
    }

    public static void lock() {
        if (locked) return;
        parallelRules.lock(CFNConfig.energyParallelWhitelist, CFNConfig.energyParallelBlacklist);
        list.sort(Comparator.reverseOrder());
        managerArray = list.toArray(new IEnergyHandlerManager[0]);
        list = null;
        var rl = new ObjectArrayList<>(referenceSet);
        referenceSet.clear();
        referenceSet = null;
        rl.sort(Comparator.reverseOrder());
        String defaultUnit = CFNConfig.defaultEnergyUnitDisplay;
        if (defaultUnit != null && !defaultUnit.isEmpty() && rl.size() > 1) {
            for (int i = 0; i < rl.size(); i++) {
                if (defaultUnit.equals(rl.get(i).unit())) {
                    if (i > 0) {
                        Pair matched = rl.remove(i);
                        rl.add(0, matched);
                    }
                    break;
                }
            }
        }
        managerUnit = rl.isEmpty() ? new Pair[]{new Pair(1, "FE", 0)} : rl.toArray(new Pair[0]);

        final List<String> blackPrefixes = new ObjectArrayList<>();
        final List<String> supplyPrefixes = new ObjectArrayList<>();
        final ReferenceSet<Class<?>> configuredBlackClasses = new ReferenceOpenHashSet<>();
        final ReferenceSet<Class<?>> configuredSupplyBlackClasses = new ReferenceOpenHashSet<>();

        collectConfiguredClasses(CFNConfig.classNames, configuredBlackClasses, blackPrefixes);
        collectConfiguredClasses(CFNConfig.supplyClassNames, configuredSupplyBlackClasses, supplyPrefixes);

        if (!blackPrefixes.isEmpty() || !supplyPrefixes.isEmpty()) {
            for (var aClass : TileEntity.REGISTRY) {
                var className = aClass.getName();
                if (!blackPrefixes.isEmpty() && !configuredBlackClasses.contains(aClass)) {
                    for (String prefix : blackPrefixes) {
                        if (className.startsWith(prefix)) {
                            configuredBlackClasses.add(aClass);
                            break;
                        }
                    }
                }
                if (!supplyPrefixes.isEmpty() && !configuredSupplyBlackClasses.contains(aClass)) {
                    for (String prefix : supplyPrefixes) {
                        if (className.startsWith(prefix)) {
                            configuredSupplyBlackClasses.add(aClass);
                            break;
                        }
                    }
                }
            }
        }

        blackPrefixArray = blackPrefixes.isEmpty() ? null : blackPrefixes.toArray(new String[0]);
        supplyPrefixArray = supplyPrefixes.isEmpty() ? null : supplyPrefixes.toArray(new String[0]);
        registeredBlackClassArray = registeredBlackClasses.isEmpty()
            ? null : registeredBlackClasses.toArray(new Class<?>[0]);
        registeredSupplyBlackClassArray = registeredSupplyBlackClasses.isEmpty()
            ? null : registeredSupplyBlackClasses.toArray(new Class<?>[0]);
        configuredBlackClassRules = configuredBlackClasses.isEmpty()
            ? null : configuredBlackClasses.toArray(new Class<?>[0]);
        configuredSupplyBlackClassRules = configuredSupplyBlackClasses.isEmpty()
            ? null : configuredSupplyBlackClasses.toArray(new Class<?>[0]);
        blackClassCache.clear();
        supplyBlackClassCache.clear();

        registeredBlackClasses.clear();
        registeredSupplyBlackClasses.clear();

        registeredBlackClasses = null;
        registeredSupplyBlackClasses = null;
        locked = true;
    }

    static boolean matchesExactClass(Class<?> clazz, @Nullable Class<?>[] exactClasses) {
        if (exactClasses == null) {
            return false;
        }
        for (Class<?> exactClass : exactClasses) {
            if (exactClass == clazz) {
                return true;
            }
        }
        return false;
    }

    static boolean matchesConfiguredClassRule(Class<?> clazz,
                                              @Nullable Class<?>[] classRules,
                                              @Nullable String[] prefixRules) {
        if (classRules != null) {
            for (Class<?> classRule : classRules) {
                if (classRule == null) continue;
                if (classRule.isAssignableFrom(clazz)) return true;
            }
        }
        if (prefixRules != null) {
            String className = clazz.getName();
            for (String prefix : prefixRules) {
                if (prefix == null) continue;
                if (className.startsWith(prefix)) return true;
            }
        }
        return false;
    }

    private static void collectConfiguredClasses(String[] names,
                                                 ReferenceSet<Class<?>> classSet,
                                                 List<String> prefixes) {
        if (names == null) return;
        for (String className : names) {
            if (className == null || className.trim().isEmpty()) continue;
            className = className.trim();
            try {
                classSet.add(Class.forName(className));
            } catch (ClassNotFoundException e) {
                prefixes.add(className);
            }
        }
    }

    @Desugar
    public record Pair(double multiplying, String unit, int p) implements Comparable<Pair> {

        @Override
        public int compareTo(@NotNull RegistryEnergyHandler.Pair o) {
            return Integer.compare(p, o.p);
        }
    }

}
