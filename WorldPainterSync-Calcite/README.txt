WorldPainter Sync for Calcite - pulls worlds from a Calcite server into WorldPainter, and merges what you change

This is an early version. It can pull worlds, merge changes into them, including builds that you move, copy or delete, show
what others change on the server, show the players and the cameras of others in the 3D view, and connect it to the chat. It
can't replace a whole world yet. For Paper servers use WorldPainterSync.jar, which can do that too.

Needs Calcite 1.0.2 or later on 64-bit Linux or Windows (x86, not ARM), and Java 21 or later on the same computer. The same
file works on both.

Install:
1. Put worldpaintersync.calcite in the plugins folder of the server, without changing its name, and restart the server.
2. Open TCP port 25580 in the firewall of the server. If Windows asks whether Java may use the network, allow it. This isn't
   needed if WorldPainter runs on the same computer as the server; its address is then localhost.
3. Type "wpsync key" on the server console and copy the key.
4. In WorldPainter: File > Pull from server. Enter the address of the server and the key.

5. To be able to merge, add the name of the world to merge_worlds in plugins/worldpaintersync/config.toml, for example
   merge_worlds = ["world"], and restart the server. Without that, WorldPainter can only look at it.

Cameras: with Options > Show my camera on the server in the 3D view, players see the camera in the game. Operators, and others
with the permission worldpaintersync.camera, can go to it with /wpcamera, and look through it with /wpspectate; they sneak to
go back to where they were. If there are more cameras, type the name of one after the command. Nothing of a camera is ever
saved in the world.

Set show_players = false to not show in WorldPainter where the players are, and chat = false to leave out the chat. For deaths
and advancements the plugin reads logs/latest.log. What is different from the plugin for Paper: the body of a player always
points the same way as the head in the 3D view, and swimming players are shown upright.

If require-trusted-plugins=true is set in calcite.properties, grant this plugin all capabilities that are listed in its
plugin.toml, which is inside worldpaintersync.calcite (a zip file).

Settings are in plugins/worldpaintersync/config.toml. Restart the server after changing them. If Java is not found, enter
the whole path of the java program there. On Windows, write it with / instead of \, for example
java = "C:/Program Files/Java/jdk-25/bin/java.exe".

How it works: a plugin of Calcite can't receive connections itself. This one therefore starts a small Java program, the
helper, to which WorldPainter connects. If something is wrong, look in plugins/worldpaintersync/helper.log. The helper stops
by itself a minute after the server has stopped. It uses at most 512 MB of memory, and usually much less.

Merging: before anything is changed, the files of that part of the world are copied to
plugins/worldpaintersync/files/backups. The last three of those are kept. To go back to one, stop the server and copy its
folders region and entities over those in dimensions/minecraft/overworld in the folder of the world. If the server or the
helper stops halfway through a merge, start it again and merge again to finish it. Chunks in which someone has built
something since you pulled the world are skipped. If merging makes the server slow, lower blocks_per_tick.

A server that sleeps because deep-sleep is on in calcite.properties can't be reached until someone joins.

To have a new key generated, stop the server, delete plugins/worldpaintersync/files/key.txt and start the server again.

Building it: see build.sh. The Java files that are shared with the plugin for Paper are in ../WorldPainterSync.
