package com.circulation.circulation_networks.registry;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class EnergyParallelRulesTest {

    @Test
    void emptyListsAllowNothing() {
        EnergyParallelRules rules = new EnergyParallelRules();
        rules.lock(new String[0], new String[0]);
        assertFalse(rules.isAllowed(Parent.class));
        assertFalse(rules.isAllowed(Child.class));
    }

    @Test
    void exactRulesMatchOnlyTheRuntimeClass() {
        EnergyParallelRules rules = new EnergyParallelRules();
        rules.registerWhitelist(Parent.class, false);
        rules.lock(new String[]{Other.class.getName()}, new String[0]);
        assertTrue(rules.isAllowed(Parent.class));
        assertFalse(rules.isAllowed(Child.class));
        assertTrue(rules.isAllowed(Other.class));
        assertFalse(rules.isAllowed(OtherChild.class));
    }

    @Test
    void baseRulesMatchSubclassesAndInterfaceImplementations() {
        EnergyParallelRules rules = new EnergyParallelRules();
        rules.registerWhitelist(Parent.class, true);
        rules.lock(new String[]{Marker.class.getName() + "@base"}, new String[0]);
        assertTrue(rules.isAllowed(Parent.class));
        assertTrue(rules.isAllowed(Child.class));
        assertTrue(rules.isAllowed(Marked.class));
        assertTrue(rules.isAllowed(MarkedChild.class));
        assertFalse(rules.isAllowed(Other.class));
    }

    @Test
    void blacklistTakesPrecedenceAcrossJavaAndFileRules() {
        EnergyParallelRules rules = new EnergyParallelRules();
        rules.registerWhitelist(Parent.class, true);
        rules.registerBlacklist(Marker.class, true);
        rules.lock(new String[]{MarkedChild.class.getName()},
            new String[]{Parent.class.getName()});
        assertFalse(rules.isAllowed(Parent.class));
        assertTrue(rules.isAllowed(Child.class));
        assertFalse(rules.isAllowed(MarkedChild.class));
    }

    @Test
    void fileClassPrefixesAndMissingClassesAreIgnored() {
        EnergyParallelRules rules = new EnergyParallelRules();
        String prefix = Parent.class.getName().substring(0, Parent.class.getName().length() - 1);
        rules.lock(new String[]{prefix, "missing.optional.mod.Tile@base", "", null},
            new String[]{"missing.optional.mod.Tile"});
        assertFalse(rules.isAllowed(Parent.class));
        assertFalse(rules.isAllowed(Child.class));
    }

    @Test
    void loadingRulesDoesNotInitializeReferencedClasses() {
        EnergyParallelRules rules = new EnergyParallelRules();
        rules.lock(new String[]{Uninitialized.class.getName()}, new String[0]);
        assertTrue(rules.isAllowed(Uninitialized.class));
    }

    @Test
    void lockingPublishesRulesOnceAndPreventsFurtherRegistration() {
        EnergyParallelRules rules = new EnergyParallelRules();
        rules.registerWhitelist(Parent.class, true);
        assertFalse(rules.isAllowed(Child.class));
        rules.lock(new String[0], new String[0]);
        assertTrue(rules.isAllowed(Child.class));
        assertThrows(IllegalStateException.class, () -> rules.registerBlacklist(Parent.class, true));
        assertThrows(IllegalStateException.class, () -> rules.registerWhitelist(Other.class, false));
        rules.lock(new String[0], new String[]{Parent.class.getName() + "@base"});
        assertTrue(rules.isAllowed(Child.class));
    }

    private static class Parent {}
    private static class Child extends Parent {}
    private static class Other {}
    private static class OtherChild extends Other {}
    private interface Marker {}
    private static class Marked implements Marker {}
    private static class MarkedChild extends Marked {}

    private static class Uninitialized {
        static {
            fail("Loading a class rule must not initialize an optional mod class");
        }
    }
}
