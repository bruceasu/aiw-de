@echo off
setlocal DisableDelayedExpansion

rem Resolve the project root independently of the caller's working directory.
pushd "%~dp0.." || exit /b 1

rem Load literal NAME=value entries without delayed expansion or command execution.
if exist ".env" (
    for /f "usebackq eol=# tokens=1,* delims==" %%A in (".env") do set "%%A=%%B"
)

if not defined DEBUG_ADDRESS set "DEBUG_ADDRESS=127.0.0.1:5005"
if not defined DEBUG_SUSPEND set "DEBUG_SUSPEND=n"
if not "%DEBUG_SUSPEND%"=="y" if not "%DEBUG_SUSPEND%"=="n" (
    >&2 echo DEBUG_SUSPEND must be y or n
    popd
    exit /b 1
)

set "startup_jvm_arguments=%STARTUP_JVM_ARGS%"
if defined startup_jvm_arguments set "startup_jvm_arguments=%startup_jvm_arguments% "
set "startup_jvm_arguments=%startup_jvm_arguments%-agentlib:jdwp=transport=dt_socket,server=y,suspend=%DEBUG_SUSPEND%,address=%DEBUG_ADDRESS%"

rem Serve editable files directly. Keep Flyway and generated resources on the normal classpath.
set "startup_jvm_arguments=%startup_jvm_arguments% -Dspring.thymeleaf.prefix=file:./src/main/resources/templates/ -Dspring.thymeleaf.cache=false"
set "startup_jvm_arguments=%startup_jvm_arguments% -Dspring.web.resources.static-locations=file:./src/main/resources/static/,classpath:/META-INF/resources/,classpath:/resources/,classpath:/static/,classpath:/public/"
set "startup_jvm_arguments=%startup_jvm_arguments% -Dspring.web.resources.cache.period=0"
set "startup_jvm_arguments=%startup_jvm_arguments% -Daiwde.desktop.launcher-script=./scripts/desktop.py"

rem --no-browser is the first launcher option; subsequent Maven arguments are passed verbatim.
if not defined AIWDE_DESKTOP_OPEN_BROWSER set "AIWDE_DESKTOP_OPEN_BROWSER=true"
set "startup_maven_arguments=%*"
if "%~1"=="--no-browser" (
    set "AIWDE_DESKTOP_OPEN_BROWSER=false"
    set "startup_jvm_arguments=%startup_jvm_arguments% -Daiwde.desktop.open.browser=false"
    if [%1]==["--no-browser"] (
        set "startup_maven_arguments=%startup_maven_arguments:~14%"
    ) else (
        set "startup_maven_arguments=%startup_maven_arguments:~12%"
    )
)

echo Starting Spring Boot with hot reload and JDWP at %DEBUG_ADDRESS% ^(suspend=%DEBUG_SUSPEND%^)
call mvn -Pdev-hot-reload -Dmaven.test.skip=true clean spring-boot:run "-Dspring-boot.run.jvmArguments=%startup_jvm_arguments%" %startup_maven_arguments%
set "startup_exit_code=%ERRORLEVEL%"
popd
endlocal & exit /b %startup_exit_code%
