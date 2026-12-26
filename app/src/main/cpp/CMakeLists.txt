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
        ${CMAKE_CURRENT_SOURCE_DIR}/../../../../native/qemu_adapter.c)
    target_compile_definitions(fireemu_core PRIVATE FIREEMU_WITH_QEMU=1)
    target_include_directories(fireemu_core PRIVATE
        ${CMAKE_CURRENT_SOURCE_DIR}
        ${QEMU_BUILD_DIR}/include
        ${QEMU_BUILD_DIR}/include/glib-2.0
        ${QEMU_BUILD_DIR}/include/pixman-1)

    # Static archives staged by native/build-qemu.sh: QEMU archives in
    # <dir>/lib (linked --whole-archive, below), cross-built sysroot
    # archives (glib/pixman/libffi/libiconv/pcre2) in <dir>/lib-sysroot
    # (linked as plain group archives).
    file(GLOB QEMU_ARCHIVES "${QEMU_BUILD_DIR}/lib/*.a")
    if(NOT QEMU_ARCHIVES)
        message(FATAL_ERROR
            "No static archives found in ${QEMU_BUILD_DIR}/lib. "
            "Re-run native/build-qemu.sh (it stages $BUILD_DIR/lib/*.a).")
    endif()
    list(SORT QEMU_ARCHIVES)

    # Link recipe mirrors the host-proven adapter-smoke link (see
    # .github/workflows/adapter-smoke.yml): QEMU's meson archives contain
    # constructor-only registration objects (e.g. hw/core/vmstate-if.o,
    # registered via TYPE_INIT) that the linker silently drops from a
    # plain archive link — missing them aborts at runtime with
    # "missing interface 'vmstate-if'". --whole-archive forces every
    # object in. libqemuutil.a is the exception: it must stay a normal
    # archive and be linked LAST (it carries stubs like fw_cfg helpers
    # that duplicate symbols in other archives when force-included).
    set(QEMU_WHOLE_ARCHIVES "")
    set(QEMU_UTIL_ARCHIVE "")
    foreach(archive IN LISTS QEMU_ARCHIVES)
        get_filename_component(archive_name "${archive}" NAME)
        if(archive_name STREQUAL "libqemuutil.a")
            set(QEMU_UTIL_ARCHIVE "${archive}")
        else()
            list(APPEND QEMU_WHOLE_ARCHIVES "${archive}")
        endif()
    endforeach()

    # Sysroot archives (glib/pixman/libffi/libiconv/pcre2): plain group
    # members, NOT whole-archive — force-including them duplicates
    # symbols against bundled copies (e.g. locale_charset).
    file(GLOB SYSROOT_ARCHIVES "${QEMU_BUILD_DIR}/lib-sysroot/*.a")
    list(SORT SYSROOT_ARCHIVES)

    target_link_libraries(fireemu_core PRIVATE
        "-Wl,--whole-archive" ${QEMU_WHOLE_ARCHIVES} "-Wl,--no-whole-archive"
        "-Wl,--no-as-needed" "-Wl,--start-group" ${SYSROOT_ARCHIVES} ${QEMU_UTIL_ARCHIVE} "-Wl,--end-group"
        z m dl)
endif()
