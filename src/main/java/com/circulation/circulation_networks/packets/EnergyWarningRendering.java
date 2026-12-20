package com.circulation.circulation_networks.packets;

import com.circulation.circulation_networks.CFNConfig;
import com.circulation.circulation_networks.CirculationFlowNetworks;
import com.circulation.circulation_networks.handlers.EnergyWarningRenderingHandler;
import com.circulation.circulation_networks.utils.Packet;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongCollection;
import it.unimi.dsi.fastutil.longs.LongList;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import org.jetbrains.annotations.NotNull;
import org.jspecify.annotations.NonNull;

import java.nio.charset.StandardCharsets;
import java.util.Objects;

public final class EnergyWarningRendering implements Packet<EnergyWarningRendering> {

    public static final Type<EnergyWarningRendering> TYPE = new Type<>(
        Identifier.parse(CirculationFlowNetworks.MOD_ID + ":energy_warning_rendering")
    );

    private static final EnergyWarningRendering IGNORED = new EnergyWarningRendering();
    private static final int MAX_DIMENSION_KEY_BYTES = 32_767;
    private String dimensionKey;
    private long sessionGeneration;
    private long revision;
    private LongList positions;

    public EnergyWarningRendering() {
    }

    public EnergyWarningRendering(String dimensionKey, long sessionGeneration, long revision,
                                  LongCollection positions) {
        this.dimensionKey = requireDimensionKey(dimensionKey);
        this.sessionGeneration = sessionGeneration;
        this.revision = revision;
        this.positions = new LongArrayList(Objects.requireNonNull(positions, "positions"));
    }

    @Override
    public @NonNull EnergyWarningRendering decode(@NonNull RegistryFriendlyByteBuf buf) {
        if (!CFNConfig.NODE.rendering.energyWarningIcons) {
            // Skip the entire client-bound frame without decoding or allocating a snapshot.
            buf.skipBytes(buf.readableBytes());
            return IGNORED;
        }
        EnergyWarningRendering message = new EnergyWarningRendering();
        message.dimensionKey = readDimensionKey(buf);
        message.sessionGeneration = buf.readLong();
        message.revision = buf.readLong();
        message.positions = readPositions(buf);
        return message;
    }

    private static String readDimensionKey(RegistryFriendlyByteBuf buf) {
        int length = buf.readInt();
        if (length <= 0 || length > MAX_DIMENSION_KEY_BYTES || length > buf.readableBytes()) {
            throw new IllegalArgumentException("Invalid dimension key byte length: " + length);
        }
        byte[] bytes = new byte[length];
        buf.readBytes(bytes);
        return requireDimensionKey(new String(bytes, StandardCharsets.UTF_8));
    }

    private static String requireDimensionKey(String dimensionKey) {
        String key = Objects.requireNonNull(dimensionKey, "dimensionKey");
        int length = key.getBytes(StandardCharsets.UTF_8).length;
        if (key.isEmpty() || length > MAX_DIMENSION_KEY_BYTES) {
            throw new IllegalArgumentException("Invalid dimension key byte length: " + length);
        }
        return key;
    }

    private static LongList readPositions(RegistryFriendlyByteBuf buf) {
        int count = buf.readInt();
        if (count < 0) {
            throw new IllegalArgumentException("Negative positions count: " + count);
        }
        int readableLongs = buf.readableBytes() / Long.BYTES;
        if (count > readableLongs) {
            throw new IllegalArgumentException("positions count " + count
                + " exceeds remaining payload capacity " + readableLongs);
        }
        LongList result = new LongArrayList(count);
        for (int index = 0; index < count; index++) {
            result.add(buf.readLong());
        }
        return result;
    }

    @Override
    public void encode(@NonNull RegistryFriendlyByteBuf buf) {
        byte[] dimensionBytes = requireDimensionKey(dimensionKey).getBytes(StandardCharsets.UTF_8);
        buf.writeInt(dimensionBytes.length);
        buf.writeBytes(dimensionBytes);
        buf.writeLong(sessionGeneration);
        buf.writeLong(revision);
        int count = positions.size();
        buf.writeInt(count);
        for (int index = 0; index < count; index++) {
            buf.writeLong(positions.getLong(index));
        }
    }

    @Override
    public void handle(@NonNull EnergyWarningRendering message, @NonNull IPayloadContext context) {
        if (message == IGNORED || !CFNConfig.NODE.rendering.energyWarningIcons) {
            return;
        }
        context.enqueueWork(() -> EnergyWarningRenderingHandler.INSTANCE.applySnapshot(
            message.dimensionKey, message.sessionGeneration, message.revision, message.positions
        ));
    }

    @NotNull
    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
