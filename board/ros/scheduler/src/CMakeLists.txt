cmake_minimum_required(VERSION 3.0.2)
project(TileCarrierWorkspace)

set(_catkin_toplevel "/opt/ros/noetic/share/catkin/cmake/toplevel.cmake")
if(NOT EXISTS "${_catkin_toplevel}")
  message(FATAL_ERROR "catkin toplevel CMake file not found: ${_catkin_toplevel}")
endif()

include("${_catkin_toplevel}")
