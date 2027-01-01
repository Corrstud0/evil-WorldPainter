#!/bin/bash
# Builds WorldPainter Sync for Calcite: target/worldpaintersync.calcite
#
# Needs a JDK of version 21 or later, and:
#   CALX     the compiler of Calx, from https://github.com/ellipog/calx/releases (which needs clang and lld)
#   CALCITE  the folder with the source of Calcite, from https://github.com/ellipog/calcite, for its plugin kit
#   SERVER   the program of a Calcite server, which packs the plugin
#
# Calx can't build for Windows on Linux. To include that, set CALX_WINDOWS to the command that runs the Windows version of
# the compiler, for example: CALX_WINDOWS="wine /path/to/calx.exe"
set -e
cd "$(dirname "$0")"
: "${CALX:=calx}" "${SERVER:=calcite}" "${CALCITE:?set CALCITE to the folder with the source of Calcite}"
CALX=$(command -v "$CALX"); SERVER=$(command -v "$SERVER")
JAVA_BIN=${JAVA_HOME:+$JAVA_HOME/bin/}
paper=../WorldPainterSync/src/main/java/org/pepsoft/worldpainter/syncplugin
rm -rf target
mkdir -p target/classes target/package/native target/package/assets

# The helper, with the parts that it shares with the plugin for Paper
"${JAVA_BIN}javac" --release 21 -encoding UTF-8 -d target/classes $(find helper -name '*.java') $paper/{WebServer,RegionFiles,Area,SyncException,ChangesFile,ChangeLog,CameraList,ChatLog}.java
"${JAVA_BIN}jar" --create --file target/package/assets/helper.jar --main-class org.pepsoft.worldpainter.syncplugin.Helper -C target/classes .

cp -r "$CALCITE/plugins/sdk" target/sdk
cp -r plugin target/plugin
(cd target/plugin && "$CALX" build --plugin worldpaintersync.calx)
cp target/plugin/worldpaintersync.so target/package/native/linux-x64.so
if [ -n "$CALX_WINDOWS" ]; then
    (cd target/plugin && $CALX_WINDOWS build --plugin worldpaintersync.calx)
    cp target/plugin/worldpaintersync.dll target/package/native/windows-x64.dll
else
    echo "CALX_WINDOWS is not set, so this will only work on Linux"
fi
cp plugin/plugin.toml target/package/
cp plugin/assets/description.md target/package/assets/
cp ../LICENSE target/package/assets/LICENSE.txt
"$SERVER" --pack-plugin target/package
mv target/package.calcite target/worldpaintersync.calcite
ls -l "$PWD/target/worldpaintersync.calcite"
