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
  ${N32_DIR}/app/store.c prototype/runtime/crc.c)
target_include_directories(n32g031-core-tests PRIVATE ${N32_DIR}/app prototype/runtime)
add_executable(n32g031-import-tests ${N32_DIR}/tests/import_test.c ${N32_DIR}/app/import.c
  ${N32_DIR}/app/store.c ${N32_DIR}/app/core.c ${N32_DIR}/app/audio.c prototype/runtime/crc.c)
target_include_directories(n32g031-import-tests PRIVATE ${N32_DIR}/app prototype/runtime)
add_executable(n32g031-trial-tests ${N32_DIR}/tests/trial_test.c ${N32_DIR}/app/trial.c)
target_include_directories(n32g031-trial-tests PRIVATE ${N32_DIR}/app)
add_executable(openfyt-scenario ${N32_DIR}/scenario.c ${N32_DIR}/scenario_main.c ${N32_DIR}/app/core.c ${N32_DIR}/app/audio.c)
target_include_directories(openfyt-scenario PRIVATE ${N32_DIR}/app)
if(CMAKE_C_COMPILER_ID STREQUAL "GNU")
  # GCC reports every sum of bytes that is stored in a byte.
  target_compile_options(n32g031-core-tests PRIVATE -Wno-conversion)
  target_compile_options(n32g031-import-tests PRIVATE -Wno-conversion)
  target_compile_options(n32g031-trial-tests PRIVATE -Wno-conversion)
  target_compile_options(openfyt-scenario PRIVATE -Wno-conversion)
endif()
add_test(NAME n32g031-core COMMAND n32g031-core-tests)
add_test(NAME n32g031-import COMMAND n32g031-import-tests)
add_test(NAME n32g031-trial COMMAND n32g031-trial-tests)
if(Python3_Interpreter_FOUND)
  add_test(NAME n32g031-scenarios COMMAND ${Python3_EXECUTABLE} ${N32_DIR}/tests/scenario_test.py $<TARGET_FILE:openfyt-scenario>)
  add_test(NAME n32g031-bench COMMAND ${Python3_EXECUTABLE} ${N32_DIR}/tests/bench_test.py)
endif()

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
  add_custom_command(OUTPUT ${N32_OUT}/openfyt.bin ${N32_OUT}/Stm32ud.bin
    COMMAND ${Python3_EXECUTABLE} ${N32_DIR}/build.py ${N32_OUT}
    DEPENDS ${N32_SOURCES} ${N32_DIR}/build.py prototype/runtime/crc.c prototype/runtime/crc.h
    VERBATIM)
  add_custom_target(n32g031-image ALL DEPENDS ${N32_OUT}/openfyt.bin ${N32_OUT}/Stm32ud.bin)
  add_test(NAME n32g031-image COMMAND ${Python3_EXECUTABLE} ${N32_DIR}/tests/image_test.py ${N32_OUT}/openfyt.bin)
  add_test(NAME n32g031-startup COMMAND ${Python3_EXECUTABLE} ${N32_DIR}/tests/startup_test.py ${N32_OUT}/openfyt.bin)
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
  if(OPENFYT_ORIGINAL_HEX)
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
