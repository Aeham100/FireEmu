# FireEmu native core library: libfireemu_core.so
#
# Default build compiles the JNI interface stub in fireemu_core.cpp, which
# honestly reports that no emulation engine is linked. The Android app then
# shows build instructions instead of a fake emulator.
#
# Linked build (experimental, see native/README.md):
#   native/build-qemu.sh <ndk-dir> <build-dir>
#   ./gradlew assembleDebug -PfireemuWithQemu=true -PqemuBuildDir=<build-dir>
# or pass -DFIREEMU_WITH_QEMU=ON -DQEMU_BUILD_DIR=<build-dir> to CMake.

cmake_minimum_required(VERSION 3.22.1)
project(fireemu_core)

option(FIREEMU_WITH_QEMU "Link the QEMU-based system emulation core" OFF)

add_library(fireemu_core SHARED fireemu_core.cpp)

if(ANDROID)
    find_library(ANDROID_LOG_LIB log)
    if(ANDROID_LOG_LIB)
        target_link_libraries(fireemu_core PRIVATE ${ANDROID_LOG_LIB})
    endif()
endif()

if(FIREEMU_WITH_QEMU)
    if(NOT QEMU_BUILD_DIR)
        message(FATAL_ERROR
            "FIREEMU_WITH_QEMU=ON requires -DQEMU_BUILD_DIR=<dir> containing the "
            "QEMU Android build produced by native/build-qemu.sh. See native/README.md.")
    endif()
    if(NOT EXISTS "${QEMU_BUILD_DIR}")
        message(FATAL_ERROR "QEMU_BUILD_DIR '${QEMU_BUILD_DIR}' does not exist.")
    endif()
    if(NOT EXISTS "${CMAKE_CURRENT_SOURCE_DIR}/fireemu_qemu.h")
        message(FATAL_ERROR
            "app/src/main/cpp/fireemu_qemu.h is missing (adapter contract header). "
            "See native/README.md.")
    endif()

    # The embedding adapter (upstream QEMU headers + staged includes).
    target_sources(fireemu_core PRIVATE
        ${CMAKE_CURRENT_SOURCE_DIR}/../../native/qemu_adapter.c)
    target_compile_definitions(fireemu_core PRIVATE FIREEMU_WITH_QEMU=1)
    target_include_directories(fireemu_core PRIVATE
        ${CMAKE_CURRENT_SOURCE_DIR}
        ${QEMU_BUILD_DIR}/include)

    # Static archives staged by native/build-qemu.sh into <dir>/lib.
    # QEMU's meson build emits many interdependent archives; link them as
    # a group so ordering does not matter. glib/pixman static archives
    # cross-built for the target must be staged there as well.
    file(GLOB QEMU_ARCHIVES "${QEMU_BUILD_DIR}/lib/*.a")
    if(NOT QEMU_ARCHIVES)
        message(FATAL_ERROR
            "No static archives found in ${QEMU_BUILD_DIR}/lib. "
            "Re-run native/build-qemu.sh (it stages $BUILD_DIR/lib/*.a).")
    endif()
    list(SORT QEMU_ARCHIVES)

    target_link_libraries(fireemu_core PRIVATE
        -Wl,--start-group ${QEMU_ARCHIVES} -Wl,--end-group
        z m dl)
endif()
