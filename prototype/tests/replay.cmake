execute_process(COMMAND "${SIM}" INPUT_FILE "${ROOT}/examples/parking.txt"
    OUTPUT_VARIABLE actual RESULT_VARIABLE rc)
file(READ "${ROOT}/examples/parking.jsonl" expected)
if(NOT rc EQUAL 0 OR NOT actual STREQUAL expected)
    message(FATAL_ERROR "Parking scenario mismatch: ${actual}")
endif()
foreach(input "wait -1" "wait 18446744073709551616" "on extra" "wait " "wait 0x10")
    file(WRITE "${CMAKE_CURRENT_BINARY_DIR}/invalid.txt" "${input}\n")
    execute_process(COMMAND "${SIM}" INPUT_FILE "${CMAKE_CURRENT_BINARY_DIR}/invalid.txt"
        RESULT_VARIABLE rc OUTPUT_VARIABLE out)
    if(NOT rc EQUAL 2 OR NOT out STREQUAL "")
        message(FATAL_ERROR "Unexpected acceptance of ${input}")
    endif()
endforeach()
