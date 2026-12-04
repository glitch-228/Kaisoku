#!/usr/bin/env python3
"""Rebuild the decoder from pinned sources, one ABI at a time. No downloads or publication."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess

PIN = 'a7a9c787341cf703dede03c2009fa460cae5e5df'  # libjxl v0.12.0
HERE = Path(__file__).resolve().parent
parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('--source', type=Path, required=True)
parser.add_argument('--ndk', type=Path, required=True)
parser.add_argument('--build-dir', type=Path, required=True)
parser.add_argument('--abis', nargs='+', default=['arm64-v8a', 'armeabi-v7a', 'x86', 'x86_64'])
parser.add_argument('--host', action='store_true')
args = parser.parse_args()
args.source = args.source.resolve()
args.build_dir = args.build_dir.resolve()
def run(cmd):
    subprocess.run(list(map(str, cmd)), check=True)
assert subprocess.check_output(['git', '-C', str(args.source), 'rev-parse', 'HEAD'], text=True).strip() == PIN
assert (args.ndk / 'source.properties').read_text().find('28.2.13676358') >= 0, 'Use pinned NDK 28.2.13676358'
submodules = subprocess.check_output(['git', '-C', str(args.source), 'submodule', 'status', '--recursive'], text=True)
assert not any(line.startswith(('-', '+', 'U')) for line in submodules.splitlines()), submodules
# Upstream 0.12 guards ARM intrinsics with the AES-specific target name. All ARM64 phones have NEON,
# but not all have AES. The corrected Highway target predicate also covers NEON_WITHOUT_AES.
header = args.source / 'lib/jxl/dec_xyb-inl.h'
original = subprocess.check_output(['git', '-C', str(args.source), 'show', PIN + ':lib/jxl/dec_xyb-inl.h']).decode()
after = original.replace('#if HWY_TARGET == HWY_NEON', '#if HWY_TARGET_IS_NEON')
assert after.count('#if HWY_TARGET_IS_NEON') == 2, 'Re-review upstream NEON code before updating this patch'
assert header.read_text() in (original, after), 'Unexpected local libjxl header changes'
dirty = subprocess.check_output(['git', '-C', str(args.source), 'diff', '--name-only', 'HEAD'], text=True).splitlines()
assert set(dirty) <= {'lib/jxl/dec_xyb-inl.h'}, 'Unexpected local libjxl source changes'
assert not subprocess.check_output(['git', '-C', str(args.source), 'ls-files', '--others', '--exclude-standard'], text=True).strip(), 'Untracked libjxl source files'
if header.read_text() != after:
    header.write_text(after)
cmake = shutil.which('cmake') or '/opt/android-sdk/cmake/3.22.1/bin/cmake'
ninja = shutil.which('ninja') or '/opt/android-sdk/cmake/3.22.1/bin/ninja'
environment = dict(os.environ, CMAKE_BUILD_PARALLEL_LEVEL='1')
records = []
for abi in (['host'] if args.host else args.abis):
    assert abi in ['host', 'arm64-v8a', 'armeabi-v7a', 'x86', 'x86_64']
    build = args.build_dir / abi
    cmd = [cmake, '-S', HERE, '-B', build, '-G', 'Ninja', '-DCMAKE_MAKE_PROGRAM=' + ninja,
           '-DCMAKE_BUILD_TYPE=MinSizeRel', '-DLIBJXL_DIR=' + str(args.source)]
    if abi != 'host':
        cmd += ['-DCMAKE_TOOLCHAIN_FILE=' + str(args.ndk.resolve() / 'build/cmake/android.toolchain.cmake'),
                '-DANDROID_ABI=' + abi, '-DANDROID_PLATFORM=android-23', '-DANDROID_STL=c++_static']
    subprocess.run(list(map(str, cmd)), check=True, env=environment)
    subprocess.run([cmake, '--build', str(build), '--target', 'jxl_check' if abi == 'host' else 'jxldec', '--', '-j1'],
                   check=True, env=environment)
    output = build / ('jxl_check' if abi == 'host' else 'libjxldec.so')
    if abi != 'host':
        target = HERE.parents[1] / 'app/src/main/jniLibs' / abi / output.name
        target.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(output, target)
    records.append(dict(abi=abi, bytes=output.stat().st_size, sha256=hashlib.sha256(output.read_bytes()).hexdigest()))
args.build_dir.mkdir(parents=True, exist_ok=True)
(args.build_dir / 'provenance.json').write_text(json.dumps(dict(libjxl=PIN, submodules=submodules,
    ndk='28.2.13676358', header_patch_sha256=hashlib.sha256(after.encode()).hexdigest(), outputs=records), indent=2))
