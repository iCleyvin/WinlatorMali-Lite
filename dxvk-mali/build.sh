#!/bin/bash
# Builds the 32-bit d3d9.dll of "DXVK 1.10.3-mali" into out/d3d9.dll. Needs git and Docker.
set -euo pipefail
cd "$(dirname "$0")"
[ -d dxvk ] || git clone -q --branch v1.10.3 --depth 1 --recurse-submodules --shallow-submodules https://github.com/doitsujin/dxvk.git
docker build -q -t dxvk-mali-build . >/dev/null
mkdir -p out
(cd dxvk && git checkout -q . && cat ../pova.h > src/util/util_pova.h && python3 ../parche.py)
docker run --rm --network none -u "$(id -u):$(id -g)" -v "$PWD:/w" -w /w/dxvk dxvk-mali-build bash -c "
  [ -d g32 ] || meson setup --cross-file build-win32.txt --buildtype release -Doptimization=2 \
    '-Dcpp_args=-mmemcpy-strategy=unrolled_loop:256:noalign,libcall:-1:noalign -mmemset-strategy=unrolled_loop:256:noalign,libcall:-1:noalign -msse4.1 -mtune=generic -mstackrealign' g32
  ninja -C g32 src/d3d9/d3d9.dll
  i686-w64-mingw32-strip -o /w/out/d3d9.dll g32/src/d3d9/d3d9.dll
  cd /w && bash cuenta.sh out/d3d9.dll"
echo "Built out/d3d9.dll. Put it in syswow64/ of dxwrapper/dxvk-1.10.3.tzst to make dxvk-1.10.3-mali.tzst."
