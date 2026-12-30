# hakuX native core (QEMU-free): FEXCore fork + reimplemented Xbox kernel.
#
# hakux_native is the core library; xboxrun runs a title from the command
# line on the device (adb shell) for the frontier loop. Cross-compiled with
# the NDK into build/native/core; the steps are in android/README.md.
cmake_minimum_required(VERSION 3.20)
project(hakux_native C CXX)

set(CMAKE_C_STANDARD 11)
set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

# ThinLTO for Release builds of everything but FEX (its own ENABLE_LTO stays
# off, fex.cmake): the decoder and the renderer ~2% lighter (the RP5, DOA2).
# The cache keeps relinking after a change to the files changed.
option(HAKUX_LTO "ThinLTO in Release builds (FEX excepted)" ON)
if(HAKUX_LTO AND CMAKE_BUILD_TYPE STREQUAL "Release")
  include(CheckIPOSupported)
  check_ipo_supported(RESULT nc_ipo LANGUAGES C CXX)
  if(nc_ipo)
    set(CMAKE_INTERPROCEDURAL_OPTIMIZATION ON)
    add_link_options("-Wl,--thinlto-cache-dir=${CMAKE_BINARY_DIR}/lto-cache")
  endif()
endif()

get_filename_component(NC_REPO "${CMAKE_CURRENT_SOURCE_DIR}/.." ABSOLUTE)
include("${CMAKE_CURRENT_SOURCE_DIR}/cmake/fex.cmake")
include("${CMAKE_CURRENT_SOURCE_DIR}/cmake/hle.cmake")

# libslirp (NC_DEPS/libslirp, 4.9.7, unmodified): the NAT backend's TCP/IP
# stack (net/nat.c), on the GLib subset plus net/slirp/glib.h. Its public
# header is copied beside the generated version header, so the core's
# include path gets only those two.
set(NC_SLIRP "${NC_DEPS}/libslirp/src")
set(SLIRP_MAJOR_VERSION 4)
set(SLIRP_MINOR_VERSION 9)
set(SLIRP_MICRO_VERSION 7)
set(SLIRP_VERSION_STRING "\"4.9.7\"")
configure_file("${NC_SLIRP}/libslirp-version.h.in" "${CMAKE_BINARY_DIR}/slirp/libslirp-version.h" @ONLY)
configure_file("${NC_SLIRP}/libslirp.h" "${CMAKE_BINARY_DIR}/slirp/libslirp.h" COPYONLY)
add_library(nc_slirp STATIC
  net/slirp/glib.c
  "${NC_SLIRP}/arp_table.c" "${NC_SLIRP}/bootp.c" "${NC_SLIRP}/cksum.c" "${NC_SLIRP}/dhcpv6.c"
  "${NC_SLIRP}/dnssearch.c" "${NC_SLIRP}/if.c" "${NC_SLIRP}/ip6_icmp.c" "${NC_SLIRP}/ip6_input.c"
  "${NC_SLIRP}/ip6_output.c" "${NC_SLIRP}/ip_icmp.c" "${NC_SLIRP}/ip_input.c" "${NC_SLIRP}/ip_output.c"
  "${NC_SLIRP}/mbuf.c" "${NC_SLIRP}/misc.c" "${NC_SLIRP}/ncsi.c" "${NC_SLIRP}/ndp_table.c"
  "${NC_SLIRP}/sbuf.c" "${NC_SLIRP}/slirp.c" "${NC_SLIRP}/socket.c" "${NC_SLIRP}/state.c"
  "${NC_SLIRP}/stream.c" "${NC_SLIRP}/tcp_input.c" "${NC_SLIRP}/tcp_output.c" "${NC_SLIRP}/tcp_subr.c"
  "${NC_SLIRP}/tcp_timer.c" "${NC_SLIRP}/tftp.c" "${NC_SLIRP}/udp.c" "${NC_SLIRP}/udp6.c"
  "${NC_SLIRP}/util.c" "${NC_SLIRP}/version.c" "${NC_SLIRP}/vmstate.c")
target_include_directories(nc_slirp BEFORE PRIVATE "${CMAKE_CURRENT_SOURCE_DIR}/net/slirp" "${NC_REPO}")
target_include_directories(nc_slirp PUBLIC "${CMAKE_BINARY_DIR}/slirp")
target_link_libraries(nc_slirp PRIVATE nc_glib)
target_compile_options(nc_slirp PRIVATE -w)

add_library(hakux_native STATIC
  core/log.c
  core/jmp.c
  core/vm.c
  core/xdvdfs.c
  core/xbe_load.c
  core/xbe_media.c
  core/mods.c
  core/options.c
  core/movie.c
  core/cheats.c
  core/xcheat.c
  core/memscan.c
  core/core.c
  core/mmio.c
  core/irq.c
  dev/nv2a.c
  dev/ports.c
  dev/usb.c
  dev/usb_hub.c
  dev/xid.c
  dev/pad_movie.c
  dev/apu/timeline.c
  dev/ohci.c
  dev/aci.c
  dev/nvnet.c
  net/net.c
  net/lan.c
  net/kai.c
  net/nat.c
  kernel/kernel.c
  kernel/pool.c
  kernel/ob.c
  kernel/ps.c
  kernel/ke.c
  kernel/mm.c
  kernel/paging.c
  kernel/ex.c
  kernel/rtl.c
  kernel/seh.c
  kernel/fixups.c
  kernel/x86mmio.c
  kernel/timer.c
  kernel/intr.c
  kernel/apc.c
  kernel/io.c
  kernel/xc.c
  kernel/xc_crypto.c
  kernel/kstate.c
  state/state.c
  state/vm_state.c
  state/save.c
  state/cache.c
  cpu/cpu.cpp
  "${NC_REPO}/hw/xbox/hle/core/xbe.c"
)
target_include_directories(hakux_native PUBLIC "${NC_REPO}")
# xxhash (single header, FEX's copy): the savestates' blob store (state/cache.c)
target_include_directories(hakux_native PRIVATE "${HAKUX_FEX_DIR}/External/xxhash")
# The HLE layer's pure modules build without QEMU in this mode.
target_compile_definitions(hakux_native PRIVATE HLE_HOST_TEST)
target_link_libraries(hakux_native PUBLIC nc_fex hakux_hle hakux_apu nc_slirp log z)
target_compile_options(hakux_native PRIVATE -Wall -Wno-unused-parameter)

set(HAKUX_ONLINE_M0 "" CACHE PATH "Path to libdatachannel v0.25.0 for the isolated System Link prototype")
if(HAKUX_ONLINE_M0)
  find_package(MbedTLS 3 CONFIG REQUIRED)
  if(NOT TARGET MbedTLS::MbedTLS)
    add_library(MbedTLS::MbedTLS ALIAS MbedTLS::mbedtls)
  endif()
  function(nc_add_m0_datachannel)
    set(BUILD_SHARED_LIBS ON)
    set(BUILD_SHARED_DEPS_LIBS OFF)
    set(NO_MEDIA ON)
    set(NO_WEBSOCKET ON)
    set(NO_EXAMPLES ON)
    set(NO_TESTS ON)
    set(USE_MBEDTLS ON)
    add_subdirectory("${HAKUX_ONLINE_M0}" "${CMAKE_BINARY_DIR}/datachannel-m0" EXCLUDE_FROM_ALL)
  endfunction()
  nc_add_m0_datachannel()
  # libslirp and usrsctp carry overlapping BSD socket helpers. Keep usrsctp
  # private to datachannel and use the unversioned Android library name.
  set_property(TARGET datachannel PROPERTY VERSION)
  set_property(TARGET datachannel PROPERTY SOVERSION)
  target_link_options(datachannel PRIVATE "LINKER:--exclude-libs,ALL")
  target_sources(hakux_native PRIVATE net/online_m0.c)
  target_compile_definitions(hakux_native PRIVATE NC_ONLINE_M0)
  target_link_libraries(hakux_native PRIVATE datachannel)
  add_executable(online_m0_smoke EXCLUDE_FROM_ALL net/online_m0.c
    "${NC_REPO}/tools/native/tests/online_m0_smoke.c")
  target_include_directories(online_m0_smoke PRIVATE "${NC_REPO}")
  target_compile_definitions(online_m0_smoke PRIVATE NC_ONLINE_M0)
  target_link_options(online_m0_smoke PRIVATE "LINKER:--wrap=sendto")
  target_link_libraries(online_m0_smoke PRIVATE datachannel-static juice-static)
endif()

# xboxrun's custom Vulkan driver ("vkdriver="): the app's code for it
# (native/app/vkdriver.c, vklayer.c), through adrenotools when NC_DEPS has it
# (cmake/app.cmake).
add_executable(xboxrun run/xboxrun.c run/capture.c app/vkdriver.c app/vklayer.c)
target_link_libraries(xboxrun PRIVATE hakux_native hakux_hle z log)
target_link_libraries(hakux_hle PUBLIC hakux_native)
target_link_libraries(nc_slirp PRIVATE hakux_native)   # nc_log

# Read DVD CHDs from a regular Android Storage Access Framework descriptor.
function(add_boxforever_chd)
  set(BUILD_SHARED_LIBS OFF)
  set(CMAKE_POSITION_INDEPENDENT_CODE ON)
  add_subdirectory("${NC_REPO}/external/libchdr" chdr EXCLUDE_FROM_ALL)
  add_library(boxforever_chd SHARED app/chd_jni.c)
  target_compile_options(boxforever_chd PRIVATE -Wall -Wextra -Wno-unused-parameter)
  target_link_libraries(boxforever_chd PRIVATE chdr-static)
endfunction()
function(add_boxforever_xdelta)
  set(BUILD_SHARED_LIBS OFF)
  set(CMAKE_POSITION_INDEPENDENT_CODE ON)
  set(XD3_BUILD_TESTS OFF)
  set(XD3_BUILD_LIB ON)
  set(XD3_ARMOR OFF)
  set(XD3_LZMA_MODE "off")
  add_subdirectory("${NC_REPO}/external/xdelta3" xdelta EXCLUDE_FROM_ALL)
  add_library(boxforever_xdelta SHARED app/xdelta_jni.c)
  target_compile_options(boxforever_xdelta PRIVATE -Wall -Wextra -Wno-unused-parameter)
  target_link_libraries(boxforever_xdelta PRIVATE xdelta3lib)
endfunction()
if(ANDROID)
  add_boxforever_chd()
  add_boxforever_xdelta()
endif()

# The hakuX app's native core library (native/app, cmake/app.cmake).
include("${CMAKE_CURRENT_SOURCE_DIR}/cmake/app.cmake")

# Optional local speech recognizer. Use a static library built for this ABI.
if(ANDROID AND TARGET hakuxcore AND BF_TINYASR_ROOT AND BF_TINYASR_LIB)
  target_compile_definitions(hakux_apu PRIVATE BF_TINYASR=1)
  target_compile_definitions(hakuxcore PRIVATE BF_TINYASR=1)
  target_include_directories(hakuxcore PRIVATE "${BF_TINYASR_ROOT}/include")
  target_link_libraries(hakuxcore PRIVATE "${BF_TINYASR_LIB}" unwind)
endif()
