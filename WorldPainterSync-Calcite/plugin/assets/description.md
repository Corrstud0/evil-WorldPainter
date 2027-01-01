# WorldPainter Sync

Connects your Calcite server to **evil-WorldPainter**, a fork of the map editor WorldPainter for Windows and Linux. Pull a world from your server, paint and shape it in WorldPainter, and merge your changes back while the server keeps running.

**This is an early version.** Try it on a copy of your world first.

## What it does

- **Pull** a world from the server into WorldPainter.
- **Merge** what you changed back into the world. Chunks in which someone has built something since you pulled the world are skipped.
- **Move, copy, turn or delete builds** in WorldPainter, and merge that too.
- **Live updates**: see in WorldPainter what others change on the server.
- **Players, chat and cameras**: see the players in WorldPainter's 3D view, chat with the server, and let players see where your camera is.

Before a merge changes anything, the files of that part of the world are copied to a backup. The last three backups are kept.

## What you need

- Calcite 1.0.2 or later, on 64-bit (x86) Linux or Windows.
- **Java 21 or later on the computer the server runs on.**
- An open TCP port, 25580 unless you change it.
- evil-WorldPainter 1.7.0 or later. Get it from [GitHub](https://github.com/Corrstud0/evil-WorldPainter/releases). The original WorldPainter can't connect to this plugin.

Players don't need to install anything.

## Setting it up

1. Install the plugin and restart the server.
2. Open TCP port 25580 in the firewall. This isn't needed if WorldPainter runs on the same computer as the server.
3. Type `wpsync key` on the server console and copy the key.
4. In WorldPainter, choose File > Pull from server. Enter the address of the server and the key.
5. To allow merging, add the name of the world to `merge_worlds` in `plugins/worldpaintersync/config.toml`, for example `merge_worlds = ["world"]`, and restart the server. Until then, WorldPainter can only read the world.

## Commands

- `/wpcamera [name]`: go to a WorldPainter camera.
- `/wpspectate [name]`: look through a WorldPainter camera. Sneak to go back.
- `/wpsync status`: show whether the plugin is listening for WorldPainter.
- `wpsync key`: show the key. Only works on the server console.

## Good to know

- **It starts a second program.** A Calcite plugin can't accept connections itself, so this one starts a small Java program that WorldPainter connects to. It uses at most 512 MB of Java memory, usually much less, and stops by itself a minute after the server has stopped.
- **Keep the key secret.** Anyone who has it can download your worlds, and change the ones in `merge_worlds`. The key itself is never sent, but the connection isn't encrypted.
- It can't replace a whole world yet.
- It has hardly been tested on real Windows servers.
- A server that is asleep because of `deep-sleep` can't be reached until someone joins.

## Credits

Based on [WorldPainter](https://www.worldpainter.net/) by Captain Chaos (pepsoft.org), but not made or supported by its author. Free software under the GNU General Public License, version 3. The source is on [GitHub](https://github.com/Corrstud0/evil-WorldPainter).
