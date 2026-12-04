@echo off
setlocal
rem Downloads (if needed) the parts of the 3.9.0 -cpu jar, joins them and checks the result.
rem Double-click this file. The finished jar appears next to it.
cd /d "%~dp0"
set "JAR=terrain-diffusion-mc-3.9.0-cpu+26.3.jar"
set "URL=https://raw.githubusercontent.com/RyanMichalak9808/terrain-diffusion-mc/master/releases/3.9.0/cpu/terrain-diffusion-mc-3.9.0-cpu%%2B26.3.jar"
set "SHA=f6a1eb19e6a11c983f099cdcb9597668fe102c24b484850a81d4b70e679c3282"

for %%P in (part0 part1) do (
  if not exist "%JAR%.%%P" (
    echo Downloading %JAR%.%%P ...
    curl -L --fail -o "%JAR%.%%P" "%URL%.%%P" || goto :fail
  )
)

echo Joining parts...
copy /b /y "%JAR%.part0"+"%JAR%.part1" "%JAR%" >nul || goto :fail

echo Checking file...
certutil -hashfile "%JAR%" SHA256 | findstr /i "%SHA%" >nul || (
  echo ERROR: the joined jar is corrupted. Delete the .part files and run this again.
  goto :fail
)

echo.
echo Done! Copy "%JAR%" into your Minecraft mods folder.
echo (You can delete the .part files now.)
pause
exit /b 0

:fail
echo Something went wrong.
pause
exit /b 1
