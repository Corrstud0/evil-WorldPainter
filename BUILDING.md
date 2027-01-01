# Building WorldPainter
## Installing dependencies
This version does not use the commercial JIDE Docking Framework. The open source JIDE Common Layer is downloaded from Maven Central automatically.

## Set up Maven toolchain
WorldPainter uses the [Maven toolchain framework](https://maven.apache.org/guides/mini/guide-using-toolchains.html) to find the JDK it needs. You need to follow the instructions on that page to configure a toolchain of type jdk and version 17 pointing to a Java 17 JDK. Note that it has not been tested whether WorldPainter will run correctly on older Java versions if you substitute a newer JDK for version 17, although in theory that should work.

## Build WorldPainter
Once all dependencies are installed and the toolchains set up you can build WorldPainter from the command line or using your favourite IDE by invoking the `install` goal on the `WorldPainter` module. There are some rudimentary tests, but they take a while to run and don't contribute much, so I recommend skipping them by adding `-DskipTests=true`.

## Run WorldPainter
Once it is built, you can run WorldPainter by invoking the `exec:exec` goal on the `WPGUI` module, or by running the main class: `org.pepsoft.worldpainter.Main`.

## Build the server plugin
The `WorldPainterSync` directory is a separate Maven project, which needs a Java 25 JDK. Build it with the `package` goal. `WorldPainterSync-Calcite` is an early version of it for [Calcite](https://calcitemc.com/) servers, which can do the same except for replacing a whole world; see `build.sh` and `README.txt` in it.

## Make a release
WorldPainter looks at the latest release on GitHub to see whether there is an update, so:

1. Increase `evil.release` in `WorldPainter/pom.xml`, and build WorldPainter. If pulling the same map from a server now gives a different result, also change `VERSION` in `PullCache.java`.
2. Create the package for Windows from that of the previous release: `python3 packaging/windows/package.py <previous WorldPainter-Windows.zip> <new WorldPainter-Windows.zip>`
3. Create a release on GitHub with the tag `v` followed by the same version number (for instance `v1.0.1`), and add the package to it. It must be called `WorldPainter-Windows.zip`. The description of the release is shown to users as what is new.

## Develop WorldPainter
For a few pointers, pitfalls and gotchas about developing WorldPainter, see [this page](https://www.worldpainter.net/trac/wiki/DevelopingWorldPainter).

## More details
For a more detailed description of the build process, see: https://www.worldpainter.net/doc/building.
