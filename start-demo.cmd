@echo off
setlocal
cd /d "%~dp0"
python scripts\run-local.py --review --rabbitmq --port 8793
if errorlevel 1 (
  echo Check the message above or .runtime logs.
  pause
)
