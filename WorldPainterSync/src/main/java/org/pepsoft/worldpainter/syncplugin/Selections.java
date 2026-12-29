package org.pepsoft.worldpainter.syncplugin;

import net.kyori.adventure.text.Component;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.block.Block;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;

/**
 * The areas that have been selected in the game, to which a sync can be limited. There is one per world.
 */
final class Selections implements Listener {
    Selections(SyncPlugin plugin) {
        this.plugin = plugin;
        wandKey = new NamespacedKey(plugin, "wand");
        file = new File(plugin.getDataFolder(), "areas.yml");
        // The name of the world is last, because it may contain spaces
        for (String line: YamlConfiguration.loadConfiguration(file).getStringList("areas")) {
            final String[] parts = line.split(" ", 5);
            try {
                selections.put(parts[4], new Selection(new Corner(Integer.parseInt(parts[0]), Integer.parseInt(parts[1])), new Corner(Integer.parseInt(parts[2]), Integer.parseInt(parts[3]))));
            } catch (ArrayIndexOutOfBoundsException | NumberFormatException e) {
                plugin.getLogger().warning("Ignoring invalid area in areas.yml: " + line);
            }
        }
    }

    /**
     * Get the area that is selected in a world, or {@code null} if there is none. May be invoked on any thread.
     */
    Area get(String world) {
        final Selection selection = selections.get(world);
        return (selection != null) ? selection.getArea() : null;
    }

    /**
     * Set one of the corners.
     *
     * @return A message about the result.
     */
    String setCorner(String world, boolean first, int x, int z) {
        final Selection selection = selections.merge(world, first ? new Selection(new Corner(x, z), null) : new Selection(null, new Corner(x, z)),
                (previous, next) -> first ? new Selection(next.first, previous.second) : new Selection(previous.first, next.second));
        save();
        final Area area = selection.getArea();
        return "Position " + (first ? 1 : 2) + ": x " + x + ", z " + z + ". " + ((area != null)
                ? ("Selected in " + world + ": " + area.getDescription())
                : ("Now set position " + (first ? 2 : 1)));
    }

    boolean clear(String world) {
        final boolean cleared = selections.remove(world) != null;
        save();
        return cleared;
    }

    ItemStack createWand() {
        final ItemStack wand = new ItemStack(Material.GOLDEN_AXE);
        wand.editMeta(meta -> {
            meta.displayName(Component.text("WorldPainter Sync area"));
            meta.lore(List.of(Component.text("Left click: position 1"), Component.text("Right click: position 2")));
            meta.getPersistentDataContainer().set(wandKey, PersistentDataType.BOOLEAN, true);
        });
        return wand;
    }

    // Also when it is not allowed to break or use the block
    @EventHandler(priority = EventPriority.LOW)
    public void onInteract(PlayerInteractEvent event) {
        final ItemStack item = event.getItem();
        if ((item == null) || (item.getType() != Material.GOLDEN_AXE) || (! item.getPersistentDataContainer().has(wandKey))) {
            return;
        }
        final Player player = event.getPlayer();
        final Action action = event.getAction();
        if ((action == Action.PHYSICAL) || (event.getHand() != EquipmentSlot.HAND) || (! player.hasPermission("worldpaintersync.admin"))) {
            return;
        }
        event.setCancelled(true);
        // It also works at a distance, to be able to select a large area
        final Block block = (event.getClickedBlock() != null) ? event.getClickedBlock() : player.getTargetBlockExact(MAX_DISTANCE);
        if (block == null) {
            player.sendMessage("There is no block there. You can also stand somewhere and type /wpsync pos1 or /wpsync pos2");
            return;
        }
        final Location location = block.getLocation();
        player.sendMessage(setCorner(location.getWorld().getName(), action.isLeftClick(), location.getBlockX(), location.getBlockZ()));
    }

    private void save() {
        final List<String> lines = new ArrayList<>();
        selections.forEach((world, selection) -> {
            if (selection.getArea() != null) {
                lines.add(selection.first.x + " " + selection.first.z + " " + selection.second.x + " " + selection.second.z + " " + world);
            }
        });
        final YamlConfiguration config = new YamlConfiguration();
        config.set("areas", lines);
        try {
            config.save(file);
        } catch (IOException e) {
            plugin.getLogger().log(Level.WARNING, "Could not save the selected areas", e);
        }
    }

    private final SyncPlugin plugin;
    private final NamespacedKey wandKey;
    private final File file;
    private final Map<String, Selection> selections = new ConcurrentHashMap<>();

    private static final int MAX_DISTANCE = 200;

    /** In blocks. */
    private record Corner(int x, int z) {}

    private record Selection(Corner first, Corner second) {
        Area getArea() {
            return ((first == null) || (second == null)) ? null
                    : new Area(Math.min(first.x, second.x) >> 4, Math.min(first.z, second.z) >> 4, Math.max(first.x, second.x) >> 4, Math.max(first.z, second.z) >> 4);
        }
    }
}
