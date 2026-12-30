package com.circulation.circulation_networks.api;

import com.circulation.circulation_networks.api.hub.HubMetadata;
import com.circulation.circulation_networks.registry.RegistryEnergyHandler;

import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;

import org.jetbrains.annotations.Nullable;

@SuppressWarnings("unused")
public interface IEnergyHandler {

    /**
     * Creates and binds an item handler. The caller owns the returned handler
     * and must invoke {@link #unbindItem()} after its transfer pass completes.
     *
     * @param stack item stack that supplies the capability
     * @param hubMetadata optional hub configuration visible to the handler
     * @return a bound handler, or {@code null} when no manager accepts the stack
     */
    static @Nullable IEnergyHandler release(ItemStack stack, @Nullable HubMetadata hubMetadata) {
        if (stack == null || stack.isEmpty()) return null;
        var m = RegistryEnergyHandler.getEnergyManager(stack);
        if (m == null) return null;
        var handler = m.newItemInstance();
        try {
            handler.bindItem(stack, hubMetadata);
            return handler;
        } catch (RuntimeException | Error failure) {
            try {
                handler.unbindItem();
            } catch (RuntimeException | Error cleanup) {
                if (cleanup != failure) failure.addSuppressed(cleanup);
            }
            throw failure;
        }
    }

    /**
     * Declares how the machine binding index owns this handler's block-entity
     * binding. The policy is fixed for the handler instance lifetime.
     *
     * @return the lifecycle policy used by {@code MachineBindingIndex}
     */
    HandlerBindingPolicy bindingPolicy();

    /**
     * Binds this handler to one block entity. The index supplies an
     * invalidation sink so capability listeners can revoke the binding without
     * polling or retaining a stale block entity reference.
     *
     * @param blockEntity bound energy block entity
     * @param invalidationSink callback to invoke when the binding becomes invalid
     */

    void bindBlockEntity(TileEntity blockEntity, HandlerInvalidationSink invalidationSink);

    /**
     * Opts this handler out of the current round. Return true only when every
     * direction and every hub using this binding can be skipped. The handler
     * owns the flag and must clear it when work becomes possible again.
     * This read must be safe on the handler's preparation thread. It must not
     * attempt a transaction, including a simulated one.
     *
     * <p>Checked before beginServerTick (also for STATIC handlers) or just
     * after bindItem. A clean machine keeps its binding, priority and credits,
     * receives no begin/end pair and is eligible to be checked next tick.
     * A mapped endpoint affects only its own routes. A shared backend affects
     * all its endpoints. Invalidation and resource cleanup still run.</p>
     */
    default boolean isClean() { return false; }

    /**
     * Optional timing for physical backends that need live capacity to answer
     * {@link #isClean()}. Structural refresh runs first. The scheduler checks
     * once on first use, including prefetch, before asking for a numeric type.
     * It preserves matching end callbacks and can replay already withdrawn
     * energy without polling the source. Mapped endpoints and item bindings
     * always use the normal early check.
     */
    interface OnDemandCleanCheck extends IEnergyHandler {
        @Override boolean isClean();
    }

    /**
     * Starts one server-tick interaction window for a bound block entity.
     * Implementations refresh volatile capability state here and must not
     * allocate a replacement binding.
     *
     * @param epoch monotonically increasing server-tick epoch
     */
    HandlerTickResult beginServerTick(long epoch);

    /**
     * Ends the current server-tick interaction window. This clears only
     * tick-local state; persistent block-entity references remain valid until
     * {@link #unbindBlockEntity()} is invoked.
     *
     * @param epoch monotonically increasing server-tick epoch
     */
    void endServerTick(long epoch);

    /**
     * Releases the current block-entity binding and every resource acquired by
     * {@link #bindBlockEntity(TileEntity, HandlerInvalidationSink)}.
     */
    void unbindBlockEntity();

    /**
     * Binds this handler to an item stack for a bounded item-transfer pass.
     * The owner must call {@link #unbindItem()} after the pass completes.
     *
     * @param itemStack bound item stack
     * @param hubMetadata optional hub configuration
     */
    void bindItem(ItemStack itemStack, @Nullable HubMetadata hubMetadata);

    /**
     * Releases the item-stack binding created by {@link #bindItem(ItemStack, HubMetadata)}.
     */
    void unbindItem();

    /**
     * Selects a lossless range for this endpoint and metadata for one tick. The scheduler
     * only calls the corresponding family of numeric methods. All budgets and results
     * must be nonnegative. Actual transfers may return less than requested, including
     * zero, and must never exceed the supplied maximum. Positive amounts consume
     * the remaining budget. A real zero closes this direction for the current tick.
     * Unaccepted energy stays with the source account.
     */
    EnergyNumericType getNumericType(@Nullable HubMetadata hubMetadata);

    /**
     * True only if the numeric canExtract/canReceive methods read capacity or a rate
     * limit without trial transactions. Their results are upper bounds for this tick,
     * never promises of delivery. The scheduler never calls those methods on a handler
     * that leaves this false. It uses a bounded real request instead. This is independent
     * of the server's permission to prepare a tile on a worker.
     */
    default boolean hasReadOnlyLimits() { return false; }

    /**
     * Confirms an outstanding input limit for the shortage overlay. Called on the
     * server after settlement, at most once per observed physical account and tick,
     * only for a positive remaining read-only limit. The result affects warnings
     * alone. Return false for a fallback limit or demand already filled elsewhere.
     * This check must never perform a transfer, including a simulated one.
     */
    default boolean hasUnmetReceiveDemand() { return true; }

    int canExtractInt(@Nullable HubMetadata hubMetadata);

    int canReceiveInt(@Nullable HubMetadata hubMetadata);

    int extractInt(int maximum, @Nullable HubMetadata hubMetadata);

    int receiveInt(int maximum, @Nullable HubMetadata hubMetadata);

    long canExtractLong(@Nullable HubMetadata hubMetadata);

    long canReceiveLong(@Nullable HubMetadata hubMetadata);

    long extractLong(long maximum, @Nullable HubMetadata hubMetadata);

    long receiveLong(long maximum, @Nullable HubMetadata hubMetadata);

    /** BIG results belong to the caller. The handler must not retain, recycle or mutate a maximum. */
    EnergyAmount canExtractBig(@Nullable HubMetadata hubMetadata);

    EnergyAmount canReceiveBig(@Nullable HubMetadata hubMetadata);

    EnergyAmount extractBig(EnergyAmount maximum, @Nullable HubMetadata hubMetadata);

    EnergyAmount receiveBig(EnergyAmount maximum, @Nullable HubMetadata hubMetadata);

    /**
     * Checks sender-side compatibility without simulating a transfer.
     *
     * @param receiveHandler prospective receiving backend
     * @param hubMetadata optional sender-grid hub configuration
     * @return whether this endpoint permits the pair
     */
    boolean canExtract(IEnergyHandler receiveHandler, @Nullable HubMetadata hubMetadata);

    /**
     * Checks receiver-side compatibility without simulating a transfer.
     *
     * @param sendHandler prospective sending backend
     * @param hubMetadata optional receiver-grid hub configuration
     * @return whether this endpoint permits the pair
     */
    boolean canReceive(IEnergyHandler sendHandler, @Nullable HubMetadata hubMetadata);

    /**
     * Resolves the endpoint's current transfer role.
     *
     * @param hubMetadata optional grid-specific hub configuration
     * @return current transfer role; never {@code null}
     */
    EnergyType getType(@Nullable HubMetadata hubMetadata);

    /** Transfer roles exposed to the routing indexes. */
    enum EnergyType {
        /** Endpoint may provide energy. */
        SEND,
        /** Endpoint may accept energy. */
        RECEIVE,
        /** Endpoint may both provide and accept energy. */
        STORAGE,
        /** Endpoint must not participate in transfer. */
        INVALID
    }
}
