@echo off
chcp 65001 >nul
cd /d "%~dp0"
echo ============ 记牌器(掼蛋/斗地主) 一键编译 ============
echo.
REM 统一使用本机已验证可编译的 JBR 17（Android Studio 自带 JDK）
set JAVA_HOME=C:\Users\00681\.jdks\jbr-17.0.14
set PATH=%JAVA_HOME%\bin;%PATH%

"%JAVA_HOME%\bin\java" -version 2>&1 | findstr /i "version" || (
  echo [X] 未找到 JBR：C:\Users\00681\.jdks\jbr-17.0.14
  echo     请确认该路径存在（或改用 Android Studio 打开本工程）。
  pause
  exit /b 1
)

echo [1/1] Gradle 编译中（首次需联网下载依赖，约 1-3 分钟）...
echo.
call gradlew.bat assembleDebug --no-daemon
echo.
if not exist app\build\outputs\apk\debug\app-debug.apk (
  echo [X] 编译失败，请查看上方报错信息。
  pause
  exit /b 1
)
copy /Y app\build\outputs\apk\debug\app-debug.apk "%~dp0..\GuandanCounter.apk" >nul
echo [OK] APK 已生成：
echo      %~dp0..\GuandanCounter.apk
echo.
echo  下一步：把 GuandanCounter.apk 拷到手机安装，首次按 README「三步标定」配置。
pause
