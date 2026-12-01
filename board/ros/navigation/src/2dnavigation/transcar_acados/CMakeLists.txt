cmake_minimum_required(VERSION 3.16)
project(transcar_acados LANGUAGES C CXX)

set(GENERATED "" CACHE PATH "Directory containing the generated solver")
set(ACADOS_INSTALL "" CACHE PATH "acados SDK installation prefix")
set(solver "${GENERATED}/acados_solver_transcar_bicycle.c")
if(NOT EXISTS "${solver}" OR NOT EXISTS "${ACADOS_INSTALL}/lib/libacados.so")
  message(FATAL_ERROR "Build the acados SDK and generate the transport solver first")
endif()
file(GLOB model_sources CONFIGURE_DEPENDS
  "${GENERATED}/transcar_bicycle_model/*.c"
  "${GENERATED}/transcar_bicycle_constraints/*.c")
add_library(transcar_acados_backend SHARED backend.cpp "${solver}" ${model_sources})
target_compile_features(transcar_acados_backend PRIVATE cxx_std_14)
target_include_directories(transcar_acados_backend PRIVATE
  ../nav_core/include "${GENERATED}"
  "${ACADOS_INSTALL}/include" "${ACADOS_INSTALL}/include/blasfeo/include" "${ACADOS_INSTALL}/include/hpipm/include")
target_link_libraries(transcar_acados_backend PRIVATE
  "${ACADOS_INSTALL}/lib/libacados.so" "${ACADOS_INSTALL}/lib/libhpipm.so" "${ACADOS_INSTALL}/lib/libblasfeo.so" m)
# Use DT_RPATH so indirect SDK dependencies also resolve beside the backend.
target_link_options(transcar_acados_backend PRIVATE "-Wl,--disable-new-dtags" "-Wl,--no-undefined")
set_target_properties(transcar_acados_backend PROPERTIES INSTALL_RPATH "$ORIGIN")
install(TARGETS transcar_acados_backend LIBRARY DESTINATION lib)
