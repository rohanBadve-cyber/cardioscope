cmake_minimum_required(VERSION 3.22.1)
project(micfilter VERSION 1.0 LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

# ── Oboe via prefab ─────────────────────────────────────────────────────────
find_package(oboe REQUIRED CONFIG)

# ── Source files ────────────────────────────────────────────────────────────
add_library(
    micfilter
    SHARED
    NotchFilter.cpp
    FirFilter.cpp
    AudioEngine.cpp
    DspProcessor.cpp
    main.cpp
)

# ── Include dirs ─────────────────────────────────────────────────────────────
target_include_directories(micfilter PRIVATE ${CMAKE_CURRENT_SOURCE_DIR})

# ── Link libraries ───────────────────────────────────────────────────────────
target_link_libraries(
    micfilter
    oboe::oboe
    android
    log
)

# ── Compiler flags ───────────────────────────────────────────────────────────
target_compile_options(micfilter PRIVATE
    -O3
    -ffast-math
    -Wall
    -Wextra
)
