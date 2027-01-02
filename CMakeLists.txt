cmake_minimum_required(VERSION 3.20)
project(OpenFYT VERSION 0.1.0 LANGUAGES C)
set(CMAKE_C_STANDARD 17)
set(CMAKE_C_STANDARD_REQUIRED ON)
set(CMAKE_C_EXTENSIONS OFF)
if(CMAKE_C_COMPILER_ID MATCHES "Clang|GNU")
  add_compile_options(-Wall -Wextra -Wpedantic -Wconversion -Wshadow -Werror)
endif()
if(CMAKE_C_COMPILER_ID STREQUAL "GNU")
  # A heuristic. It can misfire on output parameters guarded by a status.
  add_compile_options(-Wno-error=maybe-uninitialized)
endif()
add_library(model STATIC prototype/src/model.c)
target_include_directories(model PUBLIC prototype/include)
add_executable(openfyt-sim prototype/src/main.c)
target_link_libraries(openfyt-sim PRIVATE model)
enable_testing()
add_executable(model-tests prototype/tests/model_test.c)
target_link_libraries(model-tests PRIVATE model)
add_test(NAME transitions COMMAND model-tests)
add_test(NAME replay COMMAND ${CMAKE_COMMAND} -DSIM=$<TARGET_FILE:openfyt-sim>
  -DROOT=${CMAKE_CURRENT_SOURCE_DIR}/prototype -P ${CMAKE_CURRENT_SOURCE_DIR}/prototype/tests/replay.cmake)
find_package(Python3 COMPONENTS Interpreter)
if(Python3_Interpreter_FOUND)
  add_test(NAME trace COMMAND ${Python3_EXECUTABLE} ${CMAKE_CURRENT_SOURCE_DIR}/prototype/tests/trace_test.py $<TARGET_FILE:openfyt-sim>)
  add_test(NAME diff COMMAND ${Python3_EXECUTABLE} ${CMAKE_CURRENT_SOURCE_DIR}/prototype/tests/diff_test.py $<TARGET_FILE:openfyt-sim>)
  add_test(NAME oracle COMMAND ${Python3_EXECUTABLE} ${CMAKE_CURRENT_SOURCE_DIR}/docs/audit/check.py $<TARGET_FILE:openfyt-sim>)
endif()
set(RUNTIME_SOURCES)
foreach(part supervisor crc policy input link controller)
  list(APPEND RUNTIME_SOURCES ${CMAKE_CURRENT_SOURCE_DIR}/prototype/runtime/${part}.c)
endforeach()
file(GLOB RUNTIME_HEADERS CONFIGURE_DEPENDS prototype/runtime/*.h)
add_library(runtime STATIC ${RUNTIME_SOURCES})
target_include_directories(runtime PUBLIC prototype/runtime)
foreach(part supervisor policy controller)
  add_executable(${part}-tests prototype/tests/${part}_test.c)
  target_link_libraries(${part}-tests PRIVATE runtime)
  add_test(NAME ${part} COMMAND ${part}-tests)
endforeach()

# Replacement application for the N32G031 head-unit controller. See target/n32g031/README.md.
set(N32_DIR ${CMAKE_CURRENT_SOURCE_DIR}/target/n32g031)
add_executable(n32g031-core-tests ${N32_DIR}/tests/core_test.c ${N32_DIR}/app/core.c ${N32_DIR}/app/audio.c
  ${N32_DIR}/app/power_mgr.c ${N32_DIR}/app/store.c prototype/runtime/crc.c)
target_include_directories(n32g031-core-tests PRIVATE ${N32_DIR}/app prototype/runtime)
# The same controller rules built for the L6315 head unit (build.py --platform).
add_executable(n32g031-l6315-tests ${N32_DIR}/tests/core_test.c ${N32_DIR}/app/core.c ${N32_DIR}/app/audio.c
  ${N32_DIR}/app/power_mgr.c ${N32_DIR}/app/store.c prototype/runtime/crc.c)
target_include_directories(n32g031-l6315-tests PRIVATE ${N32_DIR}/app prototype/runtime)
target_compile_definitions(n32g031-l6315-tests PRIVATE PLATFORM_L6315=1)
foreach(tv IN ITEMS tv-ir no-tv-ir)
  add_executable(n32g031-${tv}-tests ${N32_DIR}/tests/core_test.c ${N32_DIR}/app/core.c ${N32_DIR}/app/audio.c
    ${N32_DIR}/app/power_mgr.c ${N32_DIR}/app/store.c prototype/runtime/crc.c)
  target_include_directories(n32g031-${tv}-tests PRIVATE ${N32_DIR}/app prototype/runtime)
endforeach()
target_compile_definitions(n32g031-tv-ir-tests PRIVATE OPENFYT_TV_IR=1)
target_compile_definitions(n32g031-no-tv-ir-tests PRIVATE OPENFYT_TV_IR=0)
add_executable(n32g031-import-tests ${N32_DIR}/tests/import_test.c ${N32_DIR}/app/import.c
  ${N32_DIR}/app/store.c ${N32_DIR}/app/core.c ${N32_DIR}/app/audio.c ${N32_DIR}/app/power_mgr.c prototype/runtime/crc.c)
target_include_directories(n32g031-import-tests PRIVATE ${N32_DIR}/app prototype/runtime)
add_executable(n32g031-trial-tests ${N32_DIR}/tests/trial_test.c ${N32_DIR}/app/trial.c)
target_include_directories(n32g031-trial-tests PRIVATE ${N32_DIR}/app)
add_executable(n32g031-storage-tests ${N32_DIR}/tests/store_test.c ${N32_DIR}/app/store.c
  ${N32_DIR}/app/core.c ${N32_DIR}/app/audio.c ${N32_DIR}/app/power_mgr.c prototype/runtime/crc.c)
target_include_directories(n32g031-storage-tests PRIVATE ${N32_DIR}/app prototype/runtime)
add_executable(openfyt-scenario ${N32_DIR}/scenario.c ${N32_DIR}/scenario_main.c ${N32_DIR}/app/core.c ${N32_DIR}/app/audio.c ${N32_DIR}/app/power_mgr.c)
target_include_directories(openfyt-scenario PRIVATE ${N32_DIR}/app)
# The controller rules with all optional parts, without each one and without any. See app/parts.h.
set(FEATURE_TESTS)
foreach(left_out NONE POWER CAN MACROS AUDIO_LOG TV_IR ALL)
  set(name n32g031-without-${left_out})
  add_executable(${name} ${N32_DIR}/tests/feature_test.c ${N32_DIR}/app/core.c ${N32_DIR}/app/audio.c ${N32_DIR}/app/power_mgr.c)
  target_include_directories(${name} PRIVATE ${N32_DIR}/app)
  if(left_out STREQUAL "ALL")
    target_compile_definitions(${name} PRIVATE FEATURE_POWER=0 FEATURE_CAN=0 FEATURE_MACROS=0 FEATURE_AUDIO_LOG=0 OPENFYT_TV_IR=0)
  elseif(left_out STREQUAL "TV_IR")
    target_compile_definitions(${name} PRIVATE OPENFYT_TV_IR=0)
  elseif(NOT left_out STREQUAL "NONE")
    target_compile_definitions(${name} PRIVATE FEATURE_${left_out}=0)
  endif()
  if(CMAKE_C_COMPILER_ID STREQUAL "GNU")
    target_compile_options(${name} PRIVATE -Wno-conversion)
  endif()
  list(APPEND FEATURE_TESTS $<TARGET_FILE:${name}>)
endforeach()
if(CMAKE_C_COMPILER_ID STREQUAL "GNU")
  # GCC reports every sum of bytes that is stored in a byte.
  target_compile_options(n32g031-core-tests PRIVATE -Wno-conversion)
  target_compile_options(n32g031-l6315-tests PRIVATE -Wno-conversion)
  target_compile_options(n32g031-tv-ir-tests PRIVATE -Wno-conversion)
  target_compile_options(n32g031-no-tv-ir-tests PRIVATE -Wno-conversion)
  target_compile_options(n32g031-import-tests PRIVATE -Wno-conversion)
  target_compile_options(n32g031-trial-tests PRIVATE -Wno-conversion)
  target_compile_options(n32g031-storage-tests PRIVATE -Wno-conversion)
  target_compile_options(openfyt-scenario PRIVATE -Wno-conversion)
endif()
add_test(NAME n32g031-core COMMAND n32g031-core-tests rest)
add_test(NAME n32g031-behavior COMMAND n32g031-core-tests behavior)
add_test(NAME n32g031-tv-ir COMMAND n32g031-tv-ir-tests behavior)
add_test(NAME n32g031-no-tv-ir COMMAND n32g031-no-tv-ir-tests behavior)
add_test(NAME n32g031-power COMMAND n32g031-core-tests power)
add_test(NAME n32g031-supply-l7870 COMMAND n32g031-core-tests platform)
add_test(NAME n32g031-supply-l6315 COMMAND n32g031-l6315-tests platform)
add_test(NAME n32g031-import COMMAND n32g031-import-tests)
add_test(NAME n32g031-trial COMMAND n32g031-trial-tests)
add_test(NAME n32g031-storage COMMAND n32g031-storage-tests)
if(Python3_Interpreter_FOUND)
  add_test(NAME n32g031-update-synthetic COMMAND ${Python3_EXECUTABLE} ${N32_DIR}/tests/update_test.py)
  add_test(NAME n32g031-audio-compare COMMAND ${Python3_EXECUTABLE} ${N32_DIR}/tests/audio_compare_test.py)
  add_test(NAME n32g031-scenarios COMMAND ${Python3_EXECUTABLE} ${N32_DIR}/tests/scenario_test.py $<TARGET_FILE:openfyt-scenario>)
  add_test(NAME n32g031-features COMMAND ${Python3_EXECUTABLE} ${N32_DIR}/tests/feature_test.py host ${FEATURE_TESTS})
  add_test(NAME n32g031-bench COMMAND ${Python3_EXECUTABLE} ${N32_DIR}/tests/bench_test.py)
endif()

# The ranges of a settings file (build.py --settings) against the firmware's own.
add_executable(n32g031-preset-tests ${N32_DIR}/tests/preset_test.c ${N32_DIR}/app/core.c ${N32_DIR}/app/audio.c ${N32_DIR}/app/power_mgr.c)
target_include_directories(n32g031-preset-tests PRIVATE ${N32_DIR}/app)
if(CMAKE_C_COMPILER_ID STREQUAL "GNU")
  target_compile_options(n32g031-preset-tests PRIVATE -Wno-conversion)
endif()
if(Python3_Interpreter_FOUND)
  add_test(NAME n32g031-preset COMMAND ${Python3_EXECUTABLE} ${N32_DIR}/tests/preset_test.py host $<TARGET_FILE:n32g031-preset-tests>)
endif()

# Opt-in compile-time audio/power gates and streaming F4 09 trace (AIP-016, AIP-017, AIP-029).
add_executable(n32g031-optin-tests ${N32_DIR}/tests/optin_test.c ${N32_DIR}/app/core.c ${N32_DIR}/app/audio.c ${N32_DIR}/app/power_mgr.c)
target_include_directories(n32g031-optin-tests PRIVATE ${N32_DIR}/app)
target_compile_options(n32g031-optin-tests PRIVATE -include ${N32_DIR}/tests/optin_defs.h)
if(CMAKE_C_COMPILER_ID STREQUAL "GNU")
  target_compile_options(n32g031-optin-tests PRIVATE -Wno-conversion)
endif()
add_test(NAME n32g031-optin COMMAND n32g031-optin-tests)

# Optional MainServer DSP gate protocol and diagnostics (OPENFYT_DSP_GATE=1).
add_executable(n32g031-dsp-gate-tests ${N32_DIR}/tests/dsp_gate_test.c ${N32_DIR}/app/core.c ${N32_DIR}/app/audio.c ${N32_DIR}/app/power_mgr.c)
target_include_directories(n32g031-dsp-gate-tests PRIVATE ${N32_DIR}/app)
target_compile_definitions(n32g031-dsp-gate-tests PRIVATE OPENFYT_DSP_GATE=1)
if(CMAKE_C_COMPILER_ID STREQUAL "GNU")
  target_compile_options(n32g031-dsp-gate-tests PRIVATE -Wno-conversion)
endif()
add_test(NAME n32g031-dsp-gate COMMAND n32g031-dsp-gate-tests)

foreach(variant IN ITEMS full no-tv-ir)
  set(audio_target n32g031-l7870-${variant}-tests)
  add_executable(${audio_target} ${N32_DIR}/tests/dsp_gate_test.c ${N32_DIR}/app/core.c
    ${N32_DIR}/app/audio.c ${N32_DIR}/app/power_mgr.c)
  target_include_directories(${audio_target} PRIVATE ${N32_DIR}/app)
  target_compile_definitions(${audio_target} PRIVATE OPENFYT_DSP_GATE=1 OPENFYT_AMP_CYCLE_MAX=3)
  if(CMAKE_C_COMPILER_ID STREQUAL "GNU")
    target_compile_options(${audio_target} PRIVATE -Wno-conversion)
  endif()
  add_test(NAME n32g031-l7870-${variant} COMMAND ${audio_target})
endforeach()
target_compile_definitions(n32g031-l7870-full-tests PRIVATE OPENFYT_TV_IR=1)
target_compile_definitions(n32g031-l7870-no-tv-ir-tests PRIVATE OPENFYT_TV_IR=0)

option(OPENFYT_EMULATE "Build and test the virtual Cortex-M0 image" OFF)
if(OPENFYT_EMULATE)
  find_package(Python3 REQUIRED COMPONENTS Interpreter)
  set(VIRTUAL_DIR ${CMAKE_CURRENT_SOURCE_DIR}/prototype/virtual)
  set(VIRTUAL_OUT ${CMAKE_CURRENT_BINARY_DIR}/virtual)
  add_library(virtual-host SHARED prototype/virtual/board.c ${RUNTIME_SOURCES})
  target_include_directories(virtual-host PRIVATE prototype/runtime)
  add_custom_command(OUTPUT ${VIRTUAL_OUT}/virtual.elf
    COMMAND ${Python3_EXECUTABLE} ${VIRTUAL_DIR}/build.py ${VIRTUAL_OUT} ${RUNTIME_SOURCES}
    DEPENDS ${RUNTIME_SOURCES} ${RUNTIME_HEADERS}
      prototype/virtual/start.S prototype/virtual/main.c prototype/virtual/board.c
      prototype/virtual/board.h prototype/virtual/memory.ld prototype/virtual/build.py
    VERBATIM)
  add_custom_target(virtual-image ALL DEPENDS ${VIRTUAL_OUT}/virtual.elf)
  foreach(suite lifecycle storage link faults-a faults-b)
    add_test(NAME cortex-m0-${suite} COMMAND ${Python3_EXECUTABLE} ${VIRTUAL_DIR}/emulate.py
      ${VIRTUAL_OUT}/virtual.elf $<TARGET_FILE:virtual-host> ${suite})
  endforeach()
  set(N32_OUT ${CMAKE_CURRENT_BINARY_DIR}/n32g031)
  file(GLOB N32_SOURCES CONFIGURE_DEPENDS ${N32_DIR}/app/*)
  add_custom_command(OUTPUT ${N32_OUT}/openfyt.bin ${N32_OUT}/Stm32ud.bin ${N32_OUT}/openfyt.elf
    COMMAND ${Python3_EXECUTABLE} ${N32_DIR}/build.py ${N32_OUT}
    DEPENDS ${N32_SOURCES} ${N32_DIR}/build.py ${N32_DIR}/presets.py prototype/runtime/crc.c prototype/runtime/crc.h
    VERBATIM)
  add_custom_target(n32g031-image ALL DEPENDS ${N32_OUT}/openfyt.bin ${N32_OUT}/Stm32ud.bin)
  # Fail the build when an image no longer fits the N32G031 flash or RAM budget.
  set(BUDGET_CHECK ${CMAKE_CURRENT_SOURCE_DIR}/.github/workflows/check_flash_budget.py)
  add_custom_command(OUTPUT ${N32_OUT}/budget.ok
    COMMAND ${Python3_EXECUTABLE} ${BUDGET_CHECK} ${N32_OUT}/openfyt.bin ${N32_OUT}/openfyt.elf
    COMMAND ${CMAKE_COMMAND} -E touch ${N32_OUT}/budget.ok
    DEPENDS ${N32_OUT}/openfyt.bin ${N32_OUT}/openfyt.elf ${BUDGET_CHECK}
    COMMENT "Checking N32G031 flash and RAM budget"
    VERBATIM)
  add_custom_target(n32g031-budget ALL DEPENDS ${N32_OUT}/budget.ok)
  # Serialize the shared image rule across parallel Make targets.
  add_dependencies(n32g031-budget n32g031-image)
  # The ALL dependency already ran the full checker. CTest only verifies its success
  # marker, avoiding the same ELF parse in every CI test run.
  add_test(NAME n32g031-budget COMMAND ${Python3_EXECUTABLE} -c
    "from pathlib import Path; assert Path(r'${N32_OUT}/budget.ok').is_file()")
  add_test(NAME n32g031-image COMMAND ${Python3_EXECUTABLE} ${N32_DIR}/tests/image_test.py ${N32_OUT}/openfyt.bin)
  add_test(NAME n32g031-features-image COMMAND ${Python3_EXECUTABLE} ${N32_DIR}/tests/feature_test.py image ${N32_OUT}/features)
  add_test(NAME n32g031-preset-image COMMAND ${Python3_EXECUTABLE} ${N32_DIR}/tests/preset_test.py image ${N32_OUT}/preset)
  add_test(NAME n32g031-platform-image COMMAND ${Python3_EXECUTABLE} ${N32_DIR}/tests/platform_test.py ${N32_OUT}/platform ${N32_OUT}/openfyt.bin)
  add_test(NAME n32g031-startup COMMAND ${Python3_EXECUTABLE} ${N32_DIR}/tests/startup_test.py ${N32_OUT}/openfyt.bin)
  add_test(NAME n32g031-erase-rx COMMAND ${Python3_EXECUTABLE} ${N32_DIR}/tests/erase_rx_test.py ${N32_OUT}/openfyt.bin)
  add_test(NAME n32g031-bus COMMAND ${Python3_EXECUTABLE} ${N32_DIR}/tests/bus_test.py ${N32_OUT}/openfyt.bin)
  add_test(NAME n32g031-board-audio COMMAND ${Python3_EXECUTABLE} ${N32_DIR}/tests/board_audio_test.py ${N32_OUT}/openfyt.bin)
  add_test(NAME n32g031-control COMMAND ${Python3_EXECUTABLE} ${N32_DIR}/tests/control_test.py
    ${N32_OUT}/openfyt.bin ${N32_OUT}/Stm32ud.bin)
  # Paths to an original HEX image and its update file, if you have them. Neither is distributed here.
  set(OPENFYT_ORIGINAL_HEX "" CACHE FILEPATH "Original firmware image to compare with")
  set(OPENFYT_ORIGINAL_UPDATE "" CACHE FILEPATH "Original update file to restore")
  if(OPENFYT_ORIGINAL_HEX AND OPENFYT_ORIGINAL_UPDATE)
    add_test(NAME n32g031-integrity COMMAND ${Python3_EXECUTABLE} ${N32_DIR}/tests/integrity_test.py
      ${N32_OUT}/openfyt.bin ${OPENFYT_ORIGINAL_HEX} ${OPENFYT_ORIGINAL_UPDATE} --quick)
    add_test(NAME n32g031-import-image COMMAND ${Python3_EXECUTABLE} ${N32_DIR}/tests/import_test.py
      ${N32_OUT}/openfyt.bin ${N32_OUT}/Stm32ud.bin ${OPENFYT_ORIGINAL_HEX} ${OPENFYT_ORIGINAL_UPDATE})
    add_test(NAME n32g031-trial-image COMMAND ${Python3_EXECUTABLE} ${N32_DIR}/tests/trial_test.py
      ${N32_OUT}/trial-test ${OPENFYT_ORIGINAL_HEX} ${OPENFYT_ORIGINAL_UPDATE})
  else()
    add_test(NAME n32g031-integrity COMMAND ${Python3_EXECUTABLE} ${N32_DIR}/tests/integrity_test.py
      ${N32_OUT}/openfyt.bin --quick)
    add_test(NAME n32g031-import-image COMMAND ${Python3_EXECUTABLE} ${N32_DIR}/tests/import_test.py
      ${N32_OUT}/openfyt.bin)
    add_test(NAME n32g031-trial-image COMMAND ${Python3_EXECUTABLE} ${N32_DIR}/tests/trial_test.py
      ${N32_OUT}/trial-test)
  endif()
  # About the seconds each needs in CI. CTest starts the longest first, so none is left to run alone at the end.
  foreach(long "trial-image 890" "import-image 670" "image 480" "control 380" "bus 350" "features-image 230")
    separate_arguments(long)
    list(GET long 0 name)
    list(GET long 1 seconds)
    set_tests_properties(n32g031-${name} PROPERTIES COST ${seconds})
  endforeach()
  if(OPENFYT_ORIGINAL_HEX)
    option(OPENFYT_STOCK_20260721 "Check the hash-pinned July 2026 stock probes" OFF)
    if(OPENFYT_STOCK_20260721)
      add_test(NAME n32g031-stock-parity COMMAND ${Python3_EXECUTABLE} ${N32_DIR}/tests/stock_parity_test.py
        ${N32_OUT}/openfyt.bin ${OPENFYT_ORIGINAL_HEX})
      add_test(NAME n32g031-recovery-parity COMMAND ${Python3_EXECUTABLE} ${N32_DIR}/tests/recovery_parity_test.py
        ${N32_OUT}/openfyt.bin ${OPENFYT_ORIGINAL_HEX})
    endif()
    foreach(speed "" --slow)
      add_test(NAME n32g031-compare${speed} COMMAND ${Python3_EXECUTABLE} ${N32_DIR}/tests/compare.py
        ${N32_OUT}/openfyt.bin ${OPENFYT_ORIGINAL_HEX} ${speed})
    endforeach()
    if(OPENFYT_ORIGINAL_UPDATE)
      add_test(NAME n32g031-update COMMAND ${Python3_EXECUTABLE} ${N32_DIR}/tests/update_test.py
        ${N32_OUT}/Stm32ud.bin ${OPENFYT_ORIGINAL_HEX} ${OPENFYT_ORIGINAL_UPDATE})
      add_test(NAME n32g031-control-install COMMAND ${Python3_EXECUTABLE} ${N32_DIR}/tests/control_test.py
        ${N32_OUT}/openfyt.bin ${N32_OUT}/Stm32ud.bin ${OPENFYT_ORIGINAL_HEX} ${OPENFYT_ORIGINAL_UPDATE})
    endif()
  endif()
endif()
