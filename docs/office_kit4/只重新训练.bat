@echo off
chcp 65001 >nul
cd /d %~dp0
set PY=C:\Users\95486\.conda\envs\gaussian\python.exe
if not exist "%PY%" (
  echo 找不到 %PY%
  pause
  exit /b 1
)
echo 沿用已建好的地图，只重新训练高斯
"%PY%" run_office.py --train_only
echo.
echo 结束。拖 output\gsplat\point_cloud.ply 进 SuperSplat
pause
