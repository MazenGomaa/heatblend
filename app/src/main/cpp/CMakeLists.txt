cmake_minimum_required(VERSION 3.22.1)
project(heatblend LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

# Optimised in every build type: the debug APK is the one tested on the phone, and its native code
# (USB frame assembly, Blend's YUV conversion) ran unoptimised.
set(CMAKE_C_FLAGS_DEBUG "${CMAKE_C_FLAGS_DEBUG} -O2")
set(CMAKE_CXX_FLAGS_DEBUG "${CMAKE_CXX_FLAGS_DEBUG} -O2")

find_library(log-lib log)

# libusb 1.0.27 (LGPL-2.1), unmodified, kept as its own shared library.
set(LIBUSB_DIR ${CMAKE_CURRENT_SOURCE_DIR}/third_party/libusb)
add_library(usb1.0 SHARED
    ${LIBUSB_DIR}/libusb/core.c
    ${LIBUSB_DIR}/libusb/descriptor.c
    ${LIBUSB_DIR}/libusb/hotplug.c
    ${LIBUSB_DIR}/libusb/io.c
    ${LIBUSB_DIR}/libusb/strerror.c
    ${LIBUSB_DIR}/libusb/sync.c
    ${LIBUSB_DIR}/libusb/os/linux_usbfs.c
    ${LIBUSB_DIR}/libusb/os/linux_netlink.c
    ${LIBUSB_DIR}/libusb/os/events_posix.c
    ${LIBUSB_DIR}/libusb/os/threads_posix.c)
target_include_directories(usb1.0 PRIVATE ${LIBUSB_DIR}/android ${LIBUSB_DIR}/libusb)
target_link_libraries(usb1.0 ${log-lib})

add_library(heatblend SHARED
    jni_bridge.cpp
    blend/yuv_to_argb.cpp
    render/picture_filter.cpp
    render/smooth.cpp
    uvc/uvc_probe.cpp
    uvc/frame_assembler.cpp
    usb/usb_session.cpp)
# Smooth and the picture filter must match Kotlin's strict float arithmetic bit for bit: no fused multiply-add (ARM64 clang contracts by default).
set_source_files_properties(render/picture_filter.cpp render/smooth.cpp PROPERTIES COMPILE_OPTIONS "-ffp-contract=off")
target_include_directories(heatblend PRIVATE ${CMAKE_CURRENT_SOURCE_DIR} ${LIBUSB_DIR}/libusb)
target_link_libraries(heatblend usb1.0 ${log-lib})
