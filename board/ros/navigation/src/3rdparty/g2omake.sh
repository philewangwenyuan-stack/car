#!/bin/bash

set -e

echo "[1/4] 安装 SuiteSparse..."
sudo apt update
sudo apt install -y libsuitesparse-dev

cd g2o
mkdir build && cd build
cmake .. \
  -DCMAKE_INSTALL_PREFIX=/usr/local \
  -DG2O_BUILD_APPS=OFF \
  -DG2O_BUILD_EXAMPLES=OFF \
  -DG2O_USE_CHOLMOD=ON \
  -DG2O_USE_SUITESPARSE=ON
make -j3
sudo make install
sudo ldconfig

echo "[4/4] 验证安装..."
if ls /usr/local/include/g2o/solvers/cholmod/linear_solver_cholmod.h >/dev/null 2>&1; then
    echo "✅ CHOLMOD 模块安装成功！"
else
    echo "❌ CHOLMOD 模块仍未安装，请检查 CMake 输出。"
fi
