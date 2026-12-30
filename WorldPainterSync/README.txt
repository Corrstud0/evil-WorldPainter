WorldPainter Sync - exchanges worlds between WorldPainter and your Minecraft server

For Paper, Purpur or another Paper based server, Minecraft 26.1 or later. Works with Multiverse-Core.

Install:
1. Put WorldPainterSync.jar in the plugins folder of the server and restart the server.
2. Open TCP port 25580 in the firewall of the server.
3. Type "wpsync key" on the server console and copy the key.
4. In WorldPainter: File > Sync to server. Enter the address of the server and the key, and press Connect.

By default the world is called "worldpainter", and is created by the first sync, surrounded by void. To use another
world, change the list in plugins/WorldPainterSync/config.yml and type "wpsync reload".

File > Pull from server opens the landscape of any normal world on the server as a new world in WorldPainter. The trees,
buildings, caves and overhangs that were there are shown in the 3D view. Areas in which something was built are locked with
the Read Only layer.

The first time all of the world is received. WorldPainter remembers the result, and after that only receives and processes
the parts that the server has saved since then, which is much faster for a large world. It takes up little disk space: only
the five worlds that were pulled the most recently are remembered. After an update of WorldPainter everything is received
once more. If you ever doubt the result, tick "Receive everything again".

If a world is missing from the list, press Connect first. Then type "wpsync status" on the console: it shows which worlds
can be pulled, by the name that the server uses for them. The world has to be loaded (/mv load <name>). A dimension from a
data pack can be pulled and merged with, but not replaced; its name is like world_mypack_mydimension.

Merge: with a world that was pulled, File > Sync to server can send only what you changed and leave the rest of the world
as it is, including caves, ores, buildings and trees. The world has to be in the list in config.yml, too. Locked areas are
not changed; remove the Read Only layer from an area to unlock it. Players can stay online. Chunks in which something was
built since you pulled the world are not changed, but locked and reported. Holes to the void can't be merged. Replacing the
whole world, on the other hand, does remove everything that was built there.

Areas: to sync only part of a large map, select it on the server first, as an operator:
- /wpsync wand gives you a golden axe: left-click a block for the first corner and right-click one for the second. Or stand
  in the corners and type /wpsync pos1 and /wpsync pos2. On the console: wpsync pos1 <x> <z> <world>.
- /wpsync area shows the selection, and /wpsync clear removes it. It is rounded to whole chunks (16 x 16 blocks), and
  always goes from the bottom to the top of the world.
- In WorldPainter, press Connect again and tick "Only the area selected on the server". It works for all three: replacing,
  merging and pulling.

Large maps are sent, and merged, in parts, one after the other. You don't have to do anything for that. To make merging
slower but easier on the server, lower max-ms-per-tick in config.yml.

Out of date: while a world that was synced or pulled is open, WorldPainter asks the server every minute whether much has
been changed there since. If so, it says so at the bottom of the window.

Live updates: tick File > Live updates from server to have WorldPainter show what changes on the server, within about 15
seconds, while a world that was pulled is open. Only the parts that have changed are sent, a few at a time, and the server
does not have to save the world for it. What you have edited in WorldPainter stays as it is. Nothing is sent to the server;
use File > Sync to server for that. Good to know:
- Chunks in which something is built are locked, like when the world is pulled.
- What players do by hand is always noticed. What other plugins, mods and commands do is noticed if it changes the surface,
  the leaves or the ground under water, but not if it is only in a cave or below a roof.
- Only chunks that are loaded are watched, so something that is changed in another way is noticed when a player gets there.
- It does not work if the world was replaced from WorldPainter since it was pulled. Pull it again first.

Camera: tick Options > Show my camera on the server in the 3D view of WorldPainter, and players see a camera where you are,
looking the same way. It works for worlds that were pulled from the server or sent to it. The camera is never saved in the
world, and disappears when you turn it off or close the 3D view.
- If several people do this, choose a name in Options > Name of my camera. It is shown above the camera, and each camera has
  its own colour. There can be ten cameras at the same time.
- /wpcamera <name> takes a player to that camera, and /wpcamera without a name to the one that moved last. Who can fly arrives right behind the camera, and everyone else on the ground below it.
- Only operators can use /wpcamera. To allow others, give them the permission worldpaintersync.camera, for example with
  LuckPerms: /lp group default permission set worldpaintersync.camera true
- Everyone who is near enough sees the camera.

Backups: the last three replaced maps, merges and replaced areas are kept in plugins/WorldPainterSync/backups. Stop the
server before you put one back. The folder of the world is world/dimensions/minecraft/<name of the world>.
- To undo replacing a world, replace its region, entities and poi folders with the ones from the backup.
- To undo a merge, copy the files in the region and entities folders of the backup (with _merge_ in its name) over the ones
  in the same folders of the world, and keep the other files. It only contains the parts of the map that were changed.
  Everything that players did there since the merge is lost, too.
- To undo replacing an area, do the same with the backup with _area_ in its name.

The key itself is never transmitted, but the map is not encrypted on its way to the server.

Build (Java 25 or later): mvn package
