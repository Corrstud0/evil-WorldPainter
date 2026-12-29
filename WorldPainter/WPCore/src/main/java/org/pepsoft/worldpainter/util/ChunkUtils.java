package org.pepsoft.worldpainter.util;

import java.util.Set;
import org.pepsoft.minecraft.Chunk;
import org.pepsoft.minecraft.MC115AnvilChunk;
import org.pepsoft.minecraft.MC118AnvilChunk;
import org.pepsoft.minecraft.SectionedChunk;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import static org.pepsoft.minecraft.Constants.STATUS_BIOMES;
import static org.pepsoft.minecraft.Constants.STATUS_STRUCTURE_STARTS;

public final class ChunkUtils {
    private ChunkUtils() {
        // Prevent instantiation
    }

    public static boolean skipChunk(Chunk chunk) {
        if ((chunk instanceof MC115AnvilChunk) || (chunk instanceof MC118AnvilChunk)) {
            String status = (chunk instanceof MC115AnvilChunk) ? ((MC115AnvilChunk) chunk).getStatus() : ((MC118AnvilChunk) chunk).getStatus();
            if (status.startsWith("minecraft:")) {
                // Later versions of Minecraft include the namespace
                status = status.substring(10);
            }
            if (STATUSES_WITHOUT_TERRAIN.contains(status)) {
                boolean nonEmptySectionFound = false;
                for (SectionedChunk.Section section: ((SectionedChunk) chunk).getSections()) {
                    if ((section != null) && (! section.isEmpty())) {
                        nonEmptySectionFound = true;
                        break;
                    }
                }
                if (! nonEmptySectionFound) {
                    if (logger.isDebugEnabled()) {
                        logger.debug("Skipping chunk {},{} because the status is {} and it is empty", chunk.getxPos(), chunk.getzPos(), status);
                    }
                    // Minecraft 1.18 seems to put lots of these empty chunks around the already generated parts; skip them
                    return true;
                }
            }
        }
        return false;
    }

    /** The stages of generating a chunk in which it is still empty. The last one is from later versions of Minecraft than 26.1. */
    private static final Set<String> STATUSES_WITHOUT_TERRAIN = Set.of(STATUS_STRUCTURE_STARTS, STATUS_BIOMES, "empty", "structure_references", "noise_biomes");
    private static final Logger logger = LoggerFactory.getLogger(ChunkUtils.class);
}