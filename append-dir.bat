@echo off
ZIP=%~1
if "%ZIP%" == "" (set "ZIP=HEAD.zip")
7z.exe a "%ZIP%" .ai/ .wt/
