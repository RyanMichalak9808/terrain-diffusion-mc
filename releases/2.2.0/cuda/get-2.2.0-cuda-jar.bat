@echo off
setlocal
rem Downloads (if needed) and joins the two parts of the -cuda jar.
rem Double-click this file. The finished jar appears next to it.
cd /d "%~dp0"
set "JAR=terrain-diffusion-mc-2.2.0-cuda+1.21.11.jar"
set "URL=https://raw.githubusercontent.com/RyanMichalak9808/terrain-diffusion-mc/master/releases/2.2.0/cuda/terrain-diffusion-mc-2.2.0-cuda%%2B1.21.11.jar"
set "SHA=87ad50922c278587d1253c1e6899d645b3b475d2a4c922e21a3e0a6313894309"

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
