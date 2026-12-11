@echo off
chcp 65001 >nul
cd /d %~dp0
set PY=C:\Users\95486\.conda\envs\gaussian\python.exe
if not exist "%PY%" (
  echo 找不到 %PY%
  pause
  exit /b 1
)
echo 休息区：hloc 建图 + 出效果图 + 高斯训练
"%PY%" run_office.py
echo.
echo 结束。效果在 output 目录里。
pause
