cmake_minimum_required(VERSION 3.22.1)
project(ptybridge LANGUAGES C)

add_library(ptybridge SHARED pty_bridge.c)

target_link_options(ptybridge PRIVATE "-Wl,-z,max-page-size=16384")
target_link_libraries(ptybridge log)
