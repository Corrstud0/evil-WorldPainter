# evil WorldPainter

This is an unofficial, modified version of [WorldPainter](https://www.worldpainter.net/) by Captain Chaos (pepsoft.org), an interactive map generator for Minecraft. It allows you to "paint" landscapes using similar tools as a regular paint program. Please don't report problems with this version to the author of the original.

## Download

Download `WorldPainter-Windows.zip` from the [latest release](https://github.com/Corrstud0/evil-WorldPainter/releases/latest), extract the whole folder and double-click `WorldPainter.exe`. You don't need to install Java. After that WorldPainter tells you when there is a new version, and can install it for you.

## What is different

* A real 3D view which you can fly through, with trees, buildings, textures and shadows, using the graphics card if possible. The caves and overhangs of a world that was pulled from a server are shown too, and can be flown into. It can be next to the map, take the place of the map, or have its own window, which can fill the screen
* Blocks in the 3D view with the shapes and textures of your own Minecraft installation, including blocks from mods and the textures of resource packs, also the one of your server. The name of the block you are looking at is shown, in the style of the Jade mod
* The text on signs, the patterns on banners and the skins of heads and players in the 3D view, for a world that was pulled from a server. The skins are downloaded from the skin server of Minecraft
* Tabs, each of which remembers its own place on the map and in the 3D view
* Synchronising with a Minecraft server: send your world to the server, merge it with what has been built there, pull a world from the server (after the first time only what has changed), let WorldPainter follow what changes on the server while you work, show the players and chat of the server in your 3D view, or show the camera of your 3D view to the players on the server, who can also look through it. This needs the `WorldPainterSync` plugin on the server (Paper 26.1 or newer); see its [README](WorldPainterSync/README.txt). There is also an early version for [Calcite](https://calcitemc.com/) servers, which can do the same except for replacing a whole world; see [its README](WorldPainterSync-Calcite/README.txt)
* Two 3D views at the same time, side by side or above each other, each with its own place
* The tools can be used directly in the 3D view
* An extrude tool, which raises or lowers a connected area at the same height as a whole
* A slope tool, which makes an even slope between two points
* A tool to move, copy, turn and delete the buildings and trees of a world that was pulled from a server. Cellars come along; it asks before it digs a hole
* A preview in the 3D view of the caves that WorldPainter will make
* A main menu with your recent worlds and server worlds, which shows whether the server is online. Right-click the picture at the top to add your own
* Full screen without a title bar, with F11, for the main window as well as the separate 3D window
* A noise painter, which paints the ground with a natural looking mix of blocks, and can import the presets of the Noise Painter of the Axiom mod
* A gradient painter, which paints a gradient of two or more blocks along a line, in a circle or by height
* A blend tool, which mixes the borders between different kinds of terrain
* A path tool for roads and river beds through any number of points, and a ruler for distances and heights
* A distort tool, which bends slopes and flat ground into natural looking shapes
* A roughen tool, which makes the edges of slopes and cliffs jagged
* A hole filler tool, which fills a hole or pit up to its rim
* Magic Select, which selects a connected area with the same ground, height, biome or water, and Lasso Select, which selects what you draw around
* Symmetry: mirror or turn what you do with the painting and shaping tools, in up to 8 directions around a centre that you choose
* Water and lava that flow to ground which is lowered next to them, and a command to fill dry holes in the water
* Keyboard shortcuts for all tools and menus, which you can change yourself
* The real outline of a brush on the map, also for brushes that are pictures
* Half blocks: slabs and layers of snow that make slopes smoother, painted where you want them. A map on which they are painted can't be opened in the original WorldPainter
* Brushes that can be limited to hollows or ridges
* A search field with pictures for choosing a block
* A faster export
* A dark theme inspired by the Axiom mod with its own icons, a larger user interface, a search field for layers, and settings windows in clear groups
* Less memory use for very tall worlds
* Automatic updates from this repository
* No dependency on the commercial JIDE Docking Framework, so it can be built with just Maven

## Distributing

WorldPainter is open source software, licensed under the GPL version 3. This means that if you distribute it, original or in modified form, you must also distribute it (including your changes) as open source under the GPL version 3 (or later). See the [LICENSE](LICENSE) file for details.

## Building

WorldPainter is a Maven project and easy to build from the command line with Maven, or using your favourite IDE. See the [BUILDING](BUILDING.md) file for details.
