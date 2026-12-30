package com.circulation.circulation_networks.manager;

import com.circulation.circulation_networks.CirculationFlowNetworks;
import net.minecraft.nbt.CompressedStreamTools;
import net.minecraft.nbt.NBTTagCompound;
import org.jetbrains.annotations.Nullable;

import java.io.BufferedOutputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

import static java.nio.file.StandardCopyOption.ATOMIC_MOVE;
import static java.nio.file.StandardCopyOption.REPLACE_EXISTING;

/** Same uncompressed 1.12.2 NBT format as CompressedStreamTools.safeWrite. All moves stay on one volume. */
final class DatFileStore {
    private static final String PENDING = ".pending";
    private static final String BACKUP = ".bak";
    private static final String[] RECOVERY_SUFFIXES = {PENDING, "_tmp", BACKUP};

    private DatFileStore() {}

    static void write(File file, @Nullable NBTTagCompound snapshot) throws IOException {
        Path live = file.toPath();
        if (snapshot == null) {
            // Retire recovery candidates first. They must never resurrect a retired channel or grid.
            for (String suffix : RECOVERY_SUFFIXES) recycle(sibling(live, suffix));
            recycle(live);
            return;
        }
        Files.createDirectories(live.getParent());
        Path pending = sibling(live, PENDING);
        if (Files.exists(pending)) recycle(pending);
        try (FileOutputStream stream = new FileOutputStream(pending.toFile());
             DataOutputStream out = new DataOutputStream(new BufferedOutputStream(stream))) {
            CompressedStreamTools.write(snapshot, out);
            out.flush();
            stream.getFD().sync();
        }
        if (Files.exists(live)) Files.copy(live, sibling(live, BACKUP), REPLACE_EXISTING);
        replace(pending, live);
    }

    private static void replace(Path source, Path target) throws IOException {
        try {
            Files.move(source, target, ATOMIC_MOVE, REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException unsupported) {
            Files.move(source, target, REPLACE_EXISTING);
        }
    }

    private static Path sibling(Path live, String suffix) {
        return live.resolveSibling(live.getFileName().toString() + suffix);
    }

    /** Recycled files stay next to the save so a world backup includes them. They never match *.dat. */
    static void recycle(Path file) throws IOException {
        if (Files.exists(file)) Files.move(file, sibling(file, "." + UUID.randomUUID() + ".recycled"));
    }

    /** Also find orphaned grid files before the normal *.dat directory walk. */
    static void recoverMissing(File directory) {
        File[] candidates = directory.listFiles();
        if (candidates == null) return;
        for (File candidate : candidates) {
            String name = candidate.getName();
            for (String suffix : RECOVERY_SUFFIXES) {
                if (!name.endsWith(".dat" + suffix)) continue;
                File live = new File(directory, name.substring(0, name.length() - suffix.length()));
                if (!live.exists()) read(live, "interrupted save");
                break;
            }
        }
    }

    @Nullable
    static NBTTagCompound read(File file, String context) {
        Path live = file.toPath();
        if (file.isFile()) {
            try {
                NBTTagCompound data = CompressedStreamTools.read(file);
                if (data != null) return data;
            } catch (IOException | RuntimeException error) {
                CirculationFlowNetworks.LOGGER.warn("Failed to read {} from {}", context, file, error);
            }
        }
        for (String suffix : RECOVERY_SUFFIXES) {
            Path candidate = sibling(live, suffix);
            if (!Files.isRegularFile(candidate)) continue;
            NBTTagCompound recovered;
            try {
                recovered = CompressedStreamTools.read(candidate.toFile());
                if (recovered == null) continue;
            } catch (IOException | RuntimeException error) {
                CirculationFlowNetworks.LOGGER.warn("Failed to read recovery copy {}", candidate, error);
                continue;
            }
            try {
                recycle(live);
                if (BACKUP.equals(suffix)) Files.copy(candidate, live);
                else replace(candidate, live);
                CirculationFlowNetworks.LOGGER.warn("Recovered {} from {}", file, candidate);
            } catch (IOException error) {
                CirculationFlowNetworks.LOGGER.error("Loaded {} but could not restore {}", candidate, file, error);
            }
            return recovered;
        }
        // Keep the only copy for manual recovery if no usable backup is available.
        return null;
    }
}
