set(PREDICT_SDK "${CMAKE_BINARY_DIR}/predict-sdk" CACHE PATH "Pinned prediction SDK cache")
file(MAKE_DIRECTORY "${PREDICT_SDK}")
file(DOWNLOAD https://raw.githubusercontent.com/nlohmann/json/v3.12.0/single_include/nlohmann/json.hpp
    "${PREDICT_SDK}/json.hpp" EXPECTED_HASH SHA256=AAF127C04CB31C406E5B04A63F1AE89369FCCDE6D8FA7CDDA1ED4F32DFC5DE63 TLS_VERIFY ON)
set(ort "${PREDICT_SDK}/onnxruntime-win-x64-1.22.0")
file(DOWNLOAD https://github.com/microsoft/onnxruntime/releases/download/v1.22.0/onnxruntime-win-x64-1.22.0.zip
    "${PREDICT_SDK}/ort.zip" EXPECTED_HASH SHA256=174C616EFC0271194488642A72F1A514E01487DA4DFE84C49296D66E40EBE0DA TLS_VERIFY ON)
if(NOT EXISTS "${ort}/lib/onnxruntime.dll")
    file(ARCHIVE_EXTRACT INPUT "${PREDICT_SDK}/ort.zip" DESTINATION "${PREDICT_SDK}")
endif()

add_executable(nativecore-predictor src/intellisense/server.cpp
    src/intellisense/ts_tokenizer.cpp src/intellisense/neural_predictor.cpp)
target_compile_features(nativecore-predictor PRIVATE cxx_std_20)
target_include_directories(nativecore-predictor SYSTEM PRIVATE "${ort}/include" "${PREDICT_SDK}")
target_link_libraries(nativecore-predictor PRIVATE ws2_32 "${ort}/lib/onnxruntime.lib")
if(MINGW)
    target_link_options(nativecore-predictor PRIVATE -municode)
endif()
add_custom_command(TARGET nativecore-predictor POST_BUILD
    COMMAND ${CMAKE_COMMAND} -E copy_if_different "${ort}/lib/onnxruntime.dll" "${ort}/LICENSE"
        "${ort}/ThirdPartyNotices.txt" "$<TARGET_FILE_DIR:nativecore-predictor>")
