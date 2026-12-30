cmake_minimum_required(VERSION 3.22.1)
project(ryad_core LANGUAGES C ASM)

add_library(ryad_core SHARED
    ryad_board.c
    ryad_board_arm64.S
    ryad_jni.c
)

target_include_directories(ryad_core PRIVATE ${CMAKE_CURRENT_SOURCE_DIR})
target_compile_features(ryad_core PRIVATE c_std_11)
set_target_properties(ryad_core PROPERTIES OUTPUT_NAME "ryad_core")
