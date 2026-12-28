#!/usr/bin/env bash
# Builds and runs the host-side C++ tests with the SDK's cmake/ninja and MSYS2 g++.
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
sdk="${ANDROID_HOME:-C:/AndroidSDK}"
bin="$sdk/cmake/3.22.1/bin"
build="$here/build"
"$bin/cmake.exe" -S "$here" -B "$build" -G Ninja "-DCMAKE_MAKE_PROGRAM=$bin/ninja.exe" "-DCMAKE_CXX_COMPILER=C:/msys64/ucrt64/bin/g++.exe"
"$bin/cmake.exe" --build "$build"
"$build/test_main.exe"
"$build/usb_session_test.exe"
