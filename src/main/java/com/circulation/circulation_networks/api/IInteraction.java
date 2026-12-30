package com.circulation.circulation_networks.api;

/**
 * Live, read-only server-thread statistics. Reading a machine renews its accounting
 * window. Recycle the input and output snapshots after use (immutable zero is safe).
 */
public interface IInteraction {
    EnergyAmount getInput();
    EnergyAmount getOutput();
    String getInputString();
    String getOutputString();
    String getInteractionTimeMicrosString();
}
