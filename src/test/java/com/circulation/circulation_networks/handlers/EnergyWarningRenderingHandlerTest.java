package com.circulation.circulation_networks.handlers;

import com.circulation.circulation_networks.CFNConfig;
import com.circulation.circulation_networks.client.render.ClientAnimationTicker;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class EnergyWarningRenderingHandlerTest {
    private final EnergyWarningRenderingHandler warnings = EnergyWarningRenderingHandler.INSTANCE;
    private final boolean original = CFNConfig.NODE.rendering.energyWarningIcons;

    @AfterEach
    void reset() {
        CFNConfig.NODE.rendering.energyWarningIcons = original;
        warnings.clear();
        ClientAnimationTicker.reset();
    }

    @Test
    void disabledClientsDropQueuedUpdatesAndClearCachedIcons() {
        assertTrue(new CFNConfig.Node.RenderingConfig().energyWarningIcons);
        CFNConfig.NODE.rendering.energyWarningIcons = true;
        warnings.applySnapshot("a", 1, 1, new LongArrayList(new long[]{11}));
        assertTrue(warnings.hasWarning("a", 11));
        CFNConfig.NODE.rendering.energyWarningIcons = false;
        assertFalse(warnings.hasWarningCandidates());
        warnings.applySnapshot("a", 1, 2, new LongArrayList(new long[]{12}));
        CFNConfig.NODE.rendering.energyWarningIcons = true;
        assertFalse(warnings.hasWarningCandidates());
        warnings.applySnapshot("a", 1, 3, new LongArrayList(new long[]{13}));
        assertTrue(warnings.hasWarning("a", 13));
    }

    @Test
    void emptySnapshotsExpiryAndServerSessionsDoNotResurrectOldPositions() {
        CFNConfig.NODE.rendering.energyWarningIcons = true;
        LongArrayList positions = new LongArrayList(new long[]{1, 1, 2});
        warnings.applySnapshot("a", 1, 3, positions);
        warnings.applySnapshot("b", 1, 4, positions);
        warnings.applySnapshot("a", 1, 4, new LongArrayList());
        warnings.applySnapshot("a", 1, 3, positions);
        assertFalse(warnings.hasWarning("a", 1));
        assertTrue(warnings.hasWarning("b", 2));
        for (int i = 0; i < 200; i++) ClientAnimationTicker.tick();
        assertTrue(warnings.hasWarning("b", 2));
        ClientAnimationTicker.tick();
        assertFalse(warnings.hasWarningCandidates());
        warnings.applySnapshot("b", 1, 4, positions);
        assertFalse(warnings.hasWarningCandidates());
        warnings.applySnapshot("b", 2, 1, positions);
        warnings.applySnapshot("b", 1, 99, new LongArrayList());
        assertTrue(warnings.hasWarning("b", 2));
    }
}
