package org.pepsoft.worldpainter.syncplugin;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.zip.GZIPInputStream;

/**
 * Reads what is needed from {@code level.dat}, which describes a map.
 *
 * @param minecraft   The version of Minecraft.
 * @param dataVersion The version of the map format.
 * @param spawnX      Where players appear.
 * @param spawnZ      Where players appear.
 */
record LevelFile(String minecraft, int dataVersion, int spawnX, int spawnZ) {
    static LevelFile read(Path file) throws IOException {
        final Map<String, Object> data;
        try (InputStream in = new BufferedInputStream(new GZIPInputStream(Files.newInputStream(file)))) {
            data = Nbt.getCompound(Nbt.read(in).get("Data"));
        }
        if (data.isEmpty()) {
            throw new IOException(file + " is not valid");
        }
        final int[] spawn = ((Nbt.getCompound(data.get("spawn")).get("pos") instanceof int[] pos) && (pos.length == 3)) ? pos : new int[3];
        return new LevelFile((Nbt.getCompound(data.get("Version")).get("Name") instanceof String name) ? name : "unknown", Nbt.getInt(data.get("DataVersion"), 0), spawn[0], spawn[2]);
    }
}
