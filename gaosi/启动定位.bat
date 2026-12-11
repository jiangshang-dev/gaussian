@echo off
chcp 65001 >nul
cd /d %~dp0
set PY=C:\Users\95486\.conda\envs\gaussian\python.exe
if not exist "%PY%" (
  echo 找不到 %PY%
  pause
  exit /b 1
)
echo 休息区视觉定位。看下面打印出来的地址，用手机浏览器打开。
"%PY%" localize_server.py --map D:\facefusion\museum\office_kit2
pause
