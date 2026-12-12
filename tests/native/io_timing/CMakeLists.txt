cmake_minimum_required(VERSION 3.20)
project(io_timing_policy_tests C)

enable_testing()
add_executable(io_timing_test read_timing_test.c)
target_include_directories(io_timing_test PRIVATE ../../..)
add_test(NAME read_timing_policy COMMAND io_timing_test)
