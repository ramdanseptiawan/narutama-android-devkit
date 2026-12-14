cmake_minimum_required(VERSION 3.22.1)
project(narutama_pty C)

add_library(narutama_pty SHARED narutama_pty.c)
target_compile_options(narutama_pty PRIVATE -Wall -Wextra -O2)
target_link_options(narutama_pty PRIVATE -Wl,-z,max-page-size=16384)
