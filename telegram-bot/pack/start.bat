@echo off
chcp 65001 >nul
cd /d "%~dp0"
title OSL bot
where node >nul 2>nul
if errorlevel 1 (
  echo.
  echo Не найден Node.js. Сейчас откроется сайт nodejs.org:
  echo скачай и установи версию LTS, потом снова запусти start.bat
  echo.
  start "" https://nodejs.org/
  pause
  exit /b
)
node bot.mjs
pause
