@echo off
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0cleanup-toolchain.ps1" %*
