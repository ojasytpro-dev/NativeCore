cmake_minimum_required(VERSION 3.24)
project(NativeCore VERSION 0.2.0 LANGUAGES CXX)

find_package(Qt6 6.8 REQUIRED COMPONENTS Widgets Network WebSockets MultimediaWidgets Svg)
find_program(CARGO_EXECUTABLE NAMES cargo REQUIRED)
set(FFMPEG_ROOT "" CACHE PATH "FFmpeg SDK containing include, lib and bin")
find_path(FFMPEG_INCLUDE_DIR libavcodec/avcodec.h HINTS "${FFMPEG_ROOT}" PATH_SUFFIXES include REQUIRED)
foreach(component avcodec avutil swscale)
    find_library(FFMPEG_${component}_LIBRARY NAMES "${component}" HINTS "${FFMPEG_ROOT}" PATH_SUFFIXES lib REQUIRED)
endforeach()

set(CMAKE_AUTORCC ON)
qt_standard_project_setup()
qt_add_executable(NativeCore WIN32
    ui-qt/main.cpp ui-qt/main_window.cpp ui-qt/main_window.h
    ui-qt/engine.cpp ui-qt/engine.h
    ui-qt/editor.cpp ui-qt/editor.h
    ui-qt/editor_workspace.cpp ui-qt/editor_workspace.h
    ui-qt/device.cpp ui-qt/device.h
    ui-qt/device_stage.cpp ui-qt/device_stage.h
    ui-qt/file_icons.cpp ui-qt/file_icons.h
    ui-qt/launchpad.cpp ui-qt/launchpad.h
    ui-qt/route_map.cpp ui-qt/route_map.h
    ui-qt/top_bar.cpp ui-qt/top_bar.h
    ui-qt/bottom_panel.cpp ui-qt/bottom_panel.h
    ui-qt/resources/resources.qrc
)
target_compile_features(NativeCore PRIVATE cxx_std_20)
target_include_directories(NativeCore PRIVATE "${FFMPEG_INCLUDE_DIR}")
target_link_libraries(NativeCore PRIVATE
    Qt6::Widgets Qt6::Network Qt6::WebSockets Qt6::MultimediaWidgets Qt6::Svg
    "${FFMPEG_avcodec_LIBRARY}" "${FFMPEG_avutil_LIBRARY}" "${FFMPEG_swscale_LIBRARY}"
)
if(MSVC)
    target_compile_options(NativeCore PRIVATE /utf-8 /W4)
endif()

set(core_manifest "${CMAKE_CURRENT_SOURCE_DIR}/core-server/Cargo.toml")
set(core_target "${CMAKE_CURRENT_BINARY_DIR}/cargo")
if(MSVC)
    set(core_arch x86_64-pc-windows-msvc)
    set(core_platform --target "${core_arch}")
    set(core_output "${core_target}/${core_arch}/release")
else()
    set(core_output "${core_target}/release")
endif()
set(core_binary "${core_output}/core-server${CMAKE_EXECUTABLE_SUFFIX}")
file(GLOB_RECURSE core_sources CONFIGURE_DEPENDS "${CMAKE_CURRENT_SOURCE_DIR}/core-server/src/*.rs")
add_custom_command(OUTPUT "${core_binary}"
    COMMAND "${CARGO_EXECUTABLE}" build --locked --release --manifest-path "${core_manifest}" --target-dir "${core_target}" ${core_platform}
    DEPENDS "${core_manifest}" "${CMAKE_CURRENT_SOURCE_DIR}/core-server/Cargo.lock"
            "${CMAKE_CURRENT_SOURCE_DIR}/src-tauri/resources/scrcpy-server" ${core_sources}
    VERBATIM
)
add_custom_target(core-server ALL DEPENDS "${core_binary}")
add_dependencies(NativeCore core-server)
add_custom_target(stage-core ALL
    COMMAND "${CMAKE_COMMAND}" -E copy_if_different "${core_binary}" "$<TARGET_FILE_DIR:NativeCore>"
    DEPENDS NativeCore core-server VERBATIM
)

install(TARGETS NativeCore RUNTIME DESTINATION .)
install(PROGRAMS "${core_binary}" DESTINATION .)
qt_generate_deploy_app_script(TARGET NativeCore OUTPUT_SCRIPT qt_deploy_script NO_UNSUPPORTED_PLATFORM_ERROR)
install(CODE "set(QT_DEPLOY_BIN_DIR \".\")")
install(SCRIPT "${qt_deploy_script}")
if(WIN32 AND FFMPEG_ROOT)
    install(DIRECTORY "${FFMPEG_ROOT}/bin/" DESTINATION . FILES_MATCHING PATTERN "*.dll")
endif()
