@echo off
rem Runs Gradle for the Android project with the build tools in %BOOSTIMISE_ANDROID_TOOLS%
rem (default: %USERPROFILE%\android-tools: Java 17, the Android SDK and Gradle). Nothing outside that folder
rem is touched: Gradle's cache and the Android user folder (with the debug key) live in it, too.
rem
rem   tools\gradle.cmd :app:assembleRelease
rem   tools\gradle.cmd :core:cli --args="help"
setlocal
if not defined BOOSTIMISE_ANDROID_TOOLS set "BOOSTIMISE_ANDROID_TOOLS=%USERPROFILE%\android-tools"
set "JAVA_HOME=%BOOSTIMISE_ANDROID_TOOLS%\jdk-17"
set "ANDROID_HOME=%BOOSTIMISE_ANDROID_TOOLS%\sdk"
set "ANDROID_SDK_ROOT=%ANDROID_HOME%"
set "GRADLE_USER_HOME=%BOOSTIMISE_ANDROID_TOOLS%\gradle-home"
set "ANDROID_USER_HOME=%BOOSTIMISE_ANDROID_TOOLS%\android-home"
set "PATH=%JAVA_HOME%\bin;%PATH%"

rem On some Windows builds a Unix-domain socket connect fails and then Java's Selector (so Gradle) cannot start.
rem patches\pipepatch.jar makes Java use TCP loopback there instead (see patches\README.txt). The short (8.3) path
rem keeps the option free of spaces.
if exist "%BOOSTIMISE_ANDROID_TOOLS%\patches\pipepatch.jar" (
    for %%I in ("%BOOSTIMISE_ANDROID_TOOLS%\patches\pipepatch.jar") do set "BX_PIPEPATCH=%%~sI"
)
rem (JDK_JAVA_OPTIONS is read by every `java` launcher, which is how Gradle starts its daemon and workers.)
if defined BX_PIPEPATCH set "JDK_JAVA_OPTIONS=--patch-module java.base=%BX_PIPEPATCH%"

cd /d "%~dp0.."
if exist "%BOOSTIMISE_ANDROID_TOOLS%\gradle-8.10.2\bin\gradle.bat" (
    call "%BOOSTIMISE_ANDROID_TOOLS%\gradle-8.10.2\bin\gradle.bat" %*
) else (
    call gradlew.bat %*
)
exit /b %ERRORLEVEL%
