cmake_minimum_required(VERSION 3.22)
project(native_tests LANGUAGES CXX)
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(NATIVE_SRC ${CMAKE_CURRENT_SOURCE_DIR}/../app/src/main/cpp)
add_executable(test_main
    test_main.cpp
    ${NATIVE_SRC}/blend/yuv_to_argb.cpp
    ${NATIVE_SRC}/render/picture_filter.cpp
    ${NATIVE_SRC}/render/smooth.cpp
    ${NATIVE_SRC}/uvc/uvc_probe.cpp
    ${NATIVE_SRC}/uvc/frame_assembler.cpp)
set_source_files_properties(${NATIVE_SRC}/render/picture_filter.cpp ${NATIVE_SRC}/render/smooth.cpp PROPERTIES COMPILE_OPTIONS "-ffp-contract=off")
target_include_directories(test_main PRIVATE ${NATIVE_SRC})
target_compile_definitions(test_main PRIVATE
    FIXTURE_DIR="${CMAKE_CURRENT_SOURCE_DIR}/../app/src/test/resources/frames"
    SMOOTH_FIXTURE_DIR="${CMAKE_CURRENT_SOURCE_DIR}/fixtures")
target_link_options(test_main PRIVATE -static)

# The USB session on a scripted libusb: libusb's own header, fake/ for its functions and for Android's log.
find_package(Threads REQUIRED)
add_executable(usb_session_test
    usb_session_test.cpp
    fake/fake_libusb.cpp
    ${NATIVE_SRC}/usb/usb_session.cpp
    ${NATIVE_SRC}/uvc/uvc_probe.cpp
    ${NATIVE_SRC}/uvc/frame_assembler.cpp)
target_include_directories(usb_session_test PRIVATE
    ${CMAKE_CURRENT_SOURCE_DIR} ${CMAKE_CURRENT_SOURCE_DIR}/fake ${NATIVE_SRC} ${NATIVE_SRC}/third_party/libusb/libusb)
target_compile_definitions(usb_session_test PRIVATE NOMINMAX)
target_link_libraries(usb_session_test PRIVATE Threads::Threads)
target_link_options(usb_session_test PRIVATE -static)
