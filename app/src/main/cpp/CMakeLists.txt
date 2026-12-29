cmake_minimum_required(VERSION 3.25)
project(phantom_aria2 LANGUAGES C CXX)

set(ARIA2_SOURCE_DIR "" CACHE PATH "aria2-next source tree")
if(NOT IS_DIRECTORY "${ARIA2_SOURCE_DIR}/src/core")
  message(FATAL_ERROR "Set ARIA2_SOURCE_DIR to the aria2-next source tree")
endif()
set(ARIA2_SUPERBUILD OFF CACHE BOOL "Use the compiled vendored dependency prefix")
set(BUILD_TESTING OFF CACHE BOOL "Skip building upstream tests in the JNI target")
add_subdirectory("${ARIA2_SOURCE_DIR}" upstream EXCLUDE_FROM_ALL)

add_library(phantom_aria2 SHARED Aria2Jni.cc)
target_compile_features(phantom_aria2 PRIVATE cxx_std_20)
target_link_libraries(phantom_aria2 PRIVATE aria2_core log)
# Do not expose symbols from libcurl, OpenSSL, libtorrent, boost etc.
target_link_options(phantom_aria2 PRIVATE -Wl,--exclude-libs,ALL -Wl,--no-undefined)
set_target_properties(phantom_aria2 PROPERTIES CXX_VISIBILITY_PRESET hidden)
