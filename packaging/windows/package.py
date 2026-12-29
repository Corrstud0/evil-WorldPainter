#!/usr/bin/env python3
"""
Create WorldPainter-Windows.zip from the package of an earlier release and the current build.

    package.py <earlier WorldPainter-Windows.zip> <new WorldPainter-Windows.zip> [<WorldPainter.exe>]

Build WorldPainter first. The Java runtime and the libraries are taken from the earlier package, so if the libraries have
changed they have to be replaced in that first, and WorldPainter.exe has to be created again with pom.xml.
"""
import os, re, sys, zipfile

here = os.path.dirname(os.path.abspath(__file__))
root = os.path.dirname(os.path.dirname(here))
base, target = sys.argv[1:3]
assert os.path.abspath(base) != os.path.abspath(target)

replacements = {name: os.path.join(here, name) for name in ('README.txt', 'LICENSE-LWJGL.txt', 'worldpainter.args', 'WorldPainter (backup launcher).bat')}
replacements['LICENSE.txt'] = os.path.join(root, 'LICENSE')
if len(sys.argv) > 3:
    replacements['WorldPainter.exe'] = sys.argv[3]
with open(os.path.join(here, 'worldpainter.args')) as f:
    libraries = set(re.search('"(.*)"', f.read()).group(1).split(';'))
for library in libraries:
    module = os.path.basename(library).split('-')[0]
    if library.endswith('-SNAPSHOT.jar'):
        replacements[library] = os.path.join(root, 'WorldPainter', module, 'target', os.path.basename(library))

with zipfile.ZipFile(base) as old, zipfile.ZipFile(target, 'w', zipfile.ZIP_DEFLATED) as new:
    names = {name[len('WorldPainter/'):] for name in old.namelist() if not name.endswith('/')} | set(replacements)
    packaged = {name for name in names if name.startswith('lib/')}
    assert packaged == libraries, 'Libraries do not match worldpainter.args: %s' % (packaged ^ libraries)
    for name in sorted(names):
        if name in replacements:
            new.write(replacements[name], 'WorldPainter/' + name)
        else:
            new.writestr(old.getinfo('WorldPainter/' + name), old.read('WorldPainter/' + name), zipfile.ZIP_DEFLATED)
    print(len(names), 'files,', len(replacements), 'replaced')
