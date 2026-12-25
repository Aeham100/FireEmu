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
            "app/src/main/cpp/fireemu_qemu.h is missing. native/build-qemu.sh generates "
            "it together with the QEMU static libraries. See native/README.md.")
    endif()

    target_compile_definitions(fireemu_core PRIVATE FIREEMU_WITH_QEMU=1)
    target_include_directories(fireemu_core PRIVATE ${QEMU_BUILD_DIR}/include)

    # Static libraries produced by native/build-qemu.sh. The exact set
    # depends on the QEMU version/configuration; the script prints the
    # resolved list and fails loudly if an expected archive is missing.
    set(QEMU_ARCHIVES
        ${QEMU_BUILD_DIR}/libqemu-arm-softmmu.a
        ${QEMU_BUILD_DIR}/libqemu-common.a
        ${QEMU_BUILD_DIR}/libqemu-user.a
        ${QEMU_BUILD_DIR}/libqemu-block.a
        ${QEMU_BUILD_DIR}/libqemu-ui.a
        ${QEMU_BUILD_DIR}/libqemu-chardev.a
        ${QEMU_BUILD_DIR}/libqemu-hw.a
        ${QEMU_BUILD_DIR}/libqemu-target-arm.a
        ${QEMU_BUILD_DIR}/libqemu-migration.a
        ${QEMU_BUILD_DIR}/libqemu-io.a
        ${QEMU_BUILD_DIR}/libqemu-authz.a
        ${QEMU_BUILD_DIR}/libqemu-crypto.a
        ${QEMU_BUILD_DIR}/libqemu-monitor.a
        ${QEMU_BUILD_DIR}/libqemu-main-loop.a
    )
    foreach(archive IN LISTS QEMU_ARCHIVES)
        if(NOT EXISTS "${archive}")
            message(FATAL_ERROR "Expected QEMU archive missing: ${archive}. Re-run native/build-qemu.sh.")
        endif()
    endforeach()

    target_link_libraries(fireemu_core PRIVATE
        ${QEMU_ARCHIVES}
        glib-2.0
        pixman-1
        z
        m
        dl)
endif()
