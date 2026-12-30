package com.circulation.circulation_networks.registry;

import it.unimi.dsi.fastutil.objects.ReferenceOpenHashSet;
import it.unimi.dsi.fastutil.objects.ReferenceSet;

import java.util.Objects;

final class EnergyParallelRules {

    private static final String BASE_SUFFIX = "@base";

    private final ReferenceSet<Class<?>> exactWhitelist = new ReferenceOpenHashSet<>();
    private final ReferenceSet<Class<?>> baseWhitelist = new ReferenceOpenHashSet<>();
    private final ReferenceSet<Class<?>> exactBlacklist = new ReferenceOpenHashSet<>();
    private final ReferenceSet<Class<?>> baseBlacklist = new ReferenceOpenHashSet<>();
    private Class<?>[] whitelistBases;
    private Class<?>[] blacklistBases;
    private volatile boolean locked;

    // ClassValue permits concurrent reads by workers and caches both matching and non-matching classes.
    private final ClassValue<Boolean> cache = new ClassValue<Boolean>() {
        @Override
        protected Boolean computeValue(Class<?> type) {
            return !matches(type, exactBlacklist, blacklistBases)
                && matches(type, exactWhitelist, whitelistBases);
        }
    };

    synchronized void registerWhitelist(Class<?> type, boolean base) {
        requireUnlocked();
        (base ? baseWhitelist : exactWhitelist).add(Objects.requireNonNull(type, "type"));
    }

    synchronized void registerBlacklist(Class<?> type, boolean base) {
        requireUnlocked();
        (base ? baseBlacklist : exactBlacklist).add(Objects.requireNonNull(type, "type"));
    }

    synchronized void lock(String[] configuredWhitelist, String[] configuredBlacklist) {
        if (locked) return;
        collectConfiguredRules(configuredWhitelist, exactWhitelist, baseWhitelist);
        collectConfiguredRules(configuredBlacklist, exactBlacklist, baseBlacklist);
        whitelistBases = baseWhitelist.toArray(new Class<?>[0]);
        blacklistBases = baseBlacklist.toArray(new Class<?>[0]);
        baseWhitelist.clear();
        baseBlacklist.clear();
        locked = true;
    }

    boolean isAllowed(Class<?> type) {
        return locked && cache.get(type);
    }

    private void requireUnlocked() {
        if (locked) {
            throw new IllegalStateException("Energy handler registry is already locked");
        }
    }

    private static boolean matches(Class<?> type, ReferenceSet<Class<?>> exact, Class<?>[] bases) {
        if (exact.contains(type)) return true;
        for (Class<?> base : bases) {
            if (base.isAssignableFrom(type)) return true;
        }
        return false;
    }

    private static void collectConfiguredRules(String[] names,
                                               ReferenceSet<Class<?>> exact,
                                               ReferenceSet<Class<?>> bases) {
        if (names == null) return;
        for (String name : names) {
            if (name == null) continue;
            name = name.trim();
            boolean base = name.endsWith(BASE_SUFFIX);
            if (base) {
                name = name.substring(0, name.length() - BASE_SUFFIX.length()).trim();
            }
            if (name.isEmpty()) continue;
            try {
                Class<?> type = Class.forName(name, false, EnergyParallelRules.class.getClassLoader());
                (base ? bases : exact).add(type);
            } catch (ClassNotFoundException | LinkageError | SecurityException ignored) {
                // Optional mod absent or class name invalid.
            }
        }
    }
}
