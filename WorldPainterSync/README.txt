WorldPainter Sync - exchanges worlds between WorldPainter and your Minecraft server

For Paper, Purpur or another Paper based server, Minecraft 26.1 or later. Works with Multiverse-Core.

Install:
1. Put WorldPainterSync.jar in the plugins folder of the server and restart the server.
2. Open TCP port 25580 in the firewall of the server.
3. Type "wpsync key" on the server console and copy the key.
4. In WorldPainter: File > Sync to server. Enter the address of the server and the key, and press Connect. After that it
   connects by itself. To use another server or key, press "Change server".

By default the world is called "worldpainter", and is created by the first sync, surrounded by void. To use another
world, change the list in plugins/WorldPainterSync/config.yml and type "wpsync reload".

File > Pull from server opens the landscape of any normal world on the server as a new world in WorldPainter. The trees,
buildings, caves and overhangs that were there are shown in the 3D view. Areas in which something was built are locked with
the Read Only layer.

The first time all of the world is received. WorldPainter remembers the result, and after that only receives and processes
the parts that the server has saved since then, which is much faster for a large world. It takes up little disk space: only
the five worlds that were pulled the most recently are remembered. After an update of WorldPainter everything is received
once more. If you ever doubt the result, tick "Receive everything again".

If a world is missing from the list, type "wpsync status" on the console: it shows which worlds can be pulled, by the
name that the server uses for them. The world has to be loaded (/mv load <name>). A dimension from a
data pack can be pulled and merged with, but not replaced; its name is like world_mypack_mydimension.

Merge: with a world that was pulled, File > Sync to server can send only what you changed and leave the rest of the world
as it is, including caves, ores, buildings and trees. The world has to be in the list in config.yml, too. Locked areas are
not changed; remove the Read Only layer from an area to unlock it. Players can stay online. Chunks in which something was
built since you pulled the world are not changed, but locked and reported. Holes to the void can't be merged. Replacing the
whole world, on the other hand, does remove everything that was built there.

Moving, copying and deleting builds: in the 3D view of WorldPainter, press T and select the Builds tool to move, copy or
delete buildings and trees of a world that was pulled. The next merge does the same on the server, also in locked areas:
- What is in chests, on signs, in item frames, etc. moves along, and so do villagers, animals and armor stands that are
  inside. If a build is copied everything is copied except for what lives.
- Cellars come along, also when a build is copied, turned or deleted. WorldPainter asks before it digs a hole, and says so
  if there is a cave or water there. You can also leave the cellar behind. The hole at the old place is filled with ground.
  Large caves below a build are not moved. If something was built in the ground at the new place, nothing is moved.
  Version 1.15.0 or later of this plugin also moves item frames on a bare stone wall in the cellar, and brings players and
  animals who are in a hole that is filled back above the ground.
- Press R or L after picking something up to turn it. This needs version 1.14.0 or later of this plugin.
- If someone has changed the build since you pulled the world, or has built something in its new location, that build is
  left alone and WorldPainter reports it.
- A build is only taken away once it is complete in its new location. If the server stops halfway, merge again.
This needs version 1.8.0 or later of this plugin.

Areas: to sync only part of a large map, select it on the server first, as an operator:
- /wpsync wand gives you a golden axe: left-click a block for the first corner and right-click one for the second. Or stand
  in the corners and type /wpsync pos1 and /wpsync pos2. On the console: wpsync pos1 <x> <z> <world>.
- /wpsync area shows the selection, and /wpsync clear removes it. It is rounded to whole chunks (16 x 16 blocks), and
  always goes from the bottom to the top of the world.
- In the window of WorldPainter the area appears by itself within a few seconds. Tick it to use only that area. It works for
  all three: replacing, merging and pulling.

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
- If several people do this, choose a name in Options > My name on the server. It is shown above the camera, and each camera has
  its own colour. There can be ten cameras at the same time.
- /wpcamera <name> takes a player to that camera, and /wpcamera without a name to the one that moved last. Who can fly arrives right behind the camera, and everyone else on the ground below it.
- Only operators can use /wpcamera. To allow others, give them the permission worldpaintersync.camera, for example with
  LuckPerms: /lp group default permission set worldpaintersync.camera true
- Everyone who is near enough sees the camera.

Players and chat: the 3D view of WorldPainter shows where the players are in a world that was pulled, the cameras of others
who use WorldPainter with their camera turned on, and what is said in the chat. Press Enter in the 3D view to say something.
All of it can be turned off in the Options of the 3D view. To turn it off for everyone, add the lines show-players: false
and chat: false to config.yml and type wpsync reload.
- What is said from WorldPainter is marked with [WorldPainter], with the name from Options > My name on the server. Commands
  can't be used.
- Only the chat that the console sees is shown, and joining, leaving, deaths and advancements. Messages between two players
  are not, and neither is what is only shown to some players or hidden by another plugin.
- Players who are hidden with a vanish plugin are not shown.
- Players are shown with their own skins, with version 1.14.0 or later of this plugin. WorldPainter downloads those from
  textures.minecraft.net, like the game does.
- Like the map, the locations and the chat are not encrypted on their way to and from the server.
- If the plugin DiscordSRV is installed, the chat works with Discord too: what is said in WorldPainter goes to the Discord
  channel of the chat, and what is said there is shown in WorldPainter. The settings of DiscordSRV (filters, mentions,
  webhooks) apply to that as well. There is nothing to set up. To turn it off, add the line discord: false to config.yml and
  type wpsync reload. To see whether it is connected, type wpsync status.
This needs version 1.9.0 or later of this plugin, and for Discord 1.10.0. Tested with DiscordSRV 1.30.6.

Main menu: WorldPainter shows there whether the server is online, and how many players there are. The latter needs version
1.12.0 or later of this plugin, and is turned off together with show-players.

Resource pack: to see the textures of your server in the 3D view of WorldPainter, choose Options > Mods and resource packs
and press "Add from server". It gets the pack that is set as resource-pack in server.properties, from the same address as
the players do. Press it again when the pack has changed. A pack that is sent by another plugin is not found; add that one
with "Add files". This needs version 1.13.0 or later of this plugin.

Backups: the last three replaced maps, merges and replaced areas are kept in plugins/WorldPainterSync/backups. Stop the
server before you put one back. The folder of the world is world/dimensions/minecraft/<name of the world>.
- To undo replacing a world, replace its region, entities and poi folders with the ones from the backup.
- To undo a merge, copy the files in the region and entities folders of the backup (with _merge_ in its name) over the ones
  in the same folders of the world, and keep the other files. It only contains the parts of the map that were changed.
  Everything that players did there since the merge is lost, too.
- To undo replacing an area, do the same with the backup with _area_ in its name.

The key itself is never transmitted, but the map is not encrypted on its way to the server.

Build (Java 25 or later): mvn package
