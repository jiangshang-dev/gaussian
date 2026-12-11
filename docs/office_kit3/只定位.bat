@echo off
chcp 65001 >nul
cd /d %~dp0
set PY=C:\Users\95486\.conda\envs\gaussian\python.exe
if not exist "%PY%" (
  echo 找不到 %PY%
  pause
  exit /b 1
)
echo 沿用已建好的地图，只给 queries 里的新照片算坐标
"%PY%" run_office.py --localize_only
echo.
echo 看 output\结果.txt
pause
