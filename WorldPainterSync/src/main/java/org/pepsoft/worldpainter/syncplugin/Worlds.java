package org.pepsoft.worldpainter.syncplugin;

import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.WorldCreator;
import org.mvplugins.multiverse.core.MultiverseCoreApi;
import org.mvplugins.multiverse.core.world.LoadedMultiverseWorld;
import org.mvplugins.multiverse.core.world.WorldManager;
import org.mvplugins.multiverse.core.world.options.CreateWorldOptions;
import org.mvplugins.multiverse.core.world.options.LoadWorldOptions;
import org.mvplugins.multiverse.core.world.options.UnloadWorldOptions;
import org.mvplugins.multiverse.core.utils.result.Attempt;

/**
 * Loads and unloads worlds, by way of Multiverse if it is installed, so that it stays aware of them and applies its
 * settings.
 */
final class Worlds {
    private Worlds() {
        // Prevent instantiation
    }

    static void load(SyncPlugin plugin, String name) throws SyncException {
        if (hasMultiverse()) {
            Multiverse.load(name, plugin.getName());
        } else {
            new WorldCreator(name).generator(plugin.getName()).createWorld();
        }
        if (Bukkit.getWorld(name) == null) {
            throw new SyncException("The server could not load the world " + name + "; see the server log.");
        }
    }

    /**
     * Unload a world, after saving everything in it, for the backup and because part of it may be kept.
     */
    static void unload(World world) throws SyncException {
        if (hasMultiverse()) {
            Multiverse.unload(world);
        } else {
            Bukkit.unloadWorld(world, true);
        }
        if (Bukkit.getWorld(world.getUID()) != null) {
            throw new SyncException("The server refused to unload the world " + world.getName() + ". Another plugin may be preventing it.");
        }
    }

    /**
     * Whether a world has a landscape that WorldPainter can show. Dimensions from data packs are not called normal, even
     * though they usually are.
     */
    static boolean canBePulled(World world) {
        return (world.getEnvironment() != World.Environment.NETHER) && (world.getEnvironment() != World.Environment.THE_END);
    }

    /**
     * Check that a world can be unloaded and loaded again.
     */
    static void checkReplaceable(World world) throws SyncException {
        if (world.getEnvironment() == World.Environment.CUSTOM) {
            throw new SyncException("The world " + world.getName() + " comes from a data pack, so it cannot be replaced while the server is running.\nPull it, and then merge what you change.");
        }
    }

    private static boolean hasMultiverse() {
        return Bukkit.getPluginManager().isPluginEnabled("Multiverse-Core");
    }

    /** Separate, so that it is not loaded without Multiverse. */
    private static final class Multiverse {
        static void load(String name, String generator) throws SyncException {
            final WorldManager manager = MultiverseCoreApi.get().getWorldManager();
            final Attempt<LoadedMultiverseWorld, ?> attempt = manager.isWorld(name)
                    ? manager.loadWorld(LoadWorldOptions.world(manager.getWorld(name).get()))
                    : manager.createWorld(CreateWorldOptions.worldName(name).generator(generator).generateStructures(false).useSpawnAdjust(false));
            if (attempt.isFailure()) {
                throw new SyncException("Multiverse could not load the world " + name + ": " + attempt.getFailureMessage().formatted());
            }
        }

        static void unload(World world) throws SyncException {
            final WorldManager manager = MultiverseCoreApi.get().getWorldManager();
            final LoadedMultiverseWorld loadedWorld = manager.getLoadedWorld(world).getOrNull();
            if (loadedWorld == null) {
                Bukkit.unloadWorld(world, true);
                return;
            }
            final Attempt<?, ?> attempt = manager.unloadWorld(UnloadWorldOptions.world(loadedWorld).saveBukkitWorld(true));
            if (attempt.isFailure()) {
                throw new SyncException("Multiverse could not unload the world " + world.getName() + ": " + attempt.getFailureMessage().formatted());
            }
        }

        static void setSpawn(World world) {
            MultiverseCoreApi.get().getWorldManager().getLoadedWorld(world).peek(loadedWorld -> loadedWorld.setSpawnLocation(world.getSpawnLocation()));
        }
    }

    static void setSpawn(World world, int x, int y, int z) {
        world.setSpawnLocation(x, y, z);
        if (hasMultiverse()) {
            // Multiverse keeps its own copy
            Multiverse.setSpawn(world);
        }
    }
}
