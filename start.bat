@echo off
chcp 65001 >nul
cd /d "%~dp0"

echo ============================================
echo   考场播音系统 - 启动 + 自动自检
echo ============================================
echo.

if not exist "data" mkdir data
if not exist "data\media" mkdir data\media

echo [1/3] 检查 JDK（需要 17 以上，本机为 24）
java -version
if errorlevel 1 (
  echo [失败] 未找到 Java，请先安装 JDK 17 以上并配置 PATH
  pause
  exit /b 1
)

echo.
echo [2/3] 启动服务（独立窗口，标题：考场播音服务）
echo       停止服务：到该窗口按 Ctrl+C
start "考场播音服务" java -Dfile.encoding=UTF-8 -jar target\exam-broadcast-0.1.0-SNAPSHOT.jar

echo.
echo [3/3] 等待服务就绪并自动自检...
set BASE=http://localhost:8080
set /a TRIES=0

:WAIT_READY
curl -s -f -o nul "%BASE%/api/system/status" >nul 2>&1
if not errorlevel 1 goto READY
set /a TRIES+=1
if %TRIES% GEQ 30 goto TIMEOUT
timeout /t 1 /nobreak >nul
goto WAIT_READY

:TIMEOUT
echo.
echo [失败] 等待 30 秒服务仍未就绪，请查看「考场播音服务」窗口的日志
pause
exit /b 1

:READY
echo.
echo ============== 自检结果 ==============
set FAIL=0

rem 1. 数据库重建
if exist "data\broadcast.db" (
  echo [通过] 数据库已就绪：data\broadcast.db
) else (
  echo [失败] 未找到 data\broadcast.db
  set FAIL=1
)

rem 2. 运行状态
curl -s -f -o nul "%BASE%/api/system/status"
if errorlevel 1 (
  echo [失败] 运行状态接口 /api/system/status
  set FAIL=1
) else (
  echo [通过] 运行状态接口 /api/system/status
)

rem 3. 开机自检门禁
curl -s -f -o nul "%BASE%/api/preflight"
if errorlevel 1 (
  echo [失败] 自检接口 /api/preflight
  set FAIL=1
) else (
  echo [通过] 自检接口 /api/preflight
)

rem 4. 关键业务接口（空库应返回 200 + 空数组）
curl -s -f -o nul "%BASE%/api/media"
if errorlevel 1 (
  echo [失败] 素材接口 /api/media
  set FAIL=1
) else (
  echo [通过] 素材接口 /api/media
)

curl -s -f -o nul "%BASE%/api/schedules"
if errorlevel 1 (
  echo [失败] 日程接口 /api/schedules
  set FAIL=1
) else (
  echo [通过] 日程接口 /api/schedules
)

curl -s -f -o nul "%BASE%/api/collections"
if errorlevel 1 (
  echo [失败] 集合接口 /api/collections
  set FAIL=1
) else (
  echo [通过] 集合接口 /api/collections
)

curl -s -f -o nul "%BASE%/api/settings/late-seconds"
if errorlevel 1 (
  echo [失败] 设置接口 /api/settings/late-seconds
  set FAIL=1
) else (
  echo [通过] 设置接口 /api/settings/late-seconds
)

curl -s -f -o nul "%BASE%/api/logs?days=7&status=all"
if errorlevel 1 (
  echo [失败] 日志接口 /api/logs
  set FAIL=1
) else (
  echo [通过] 日志接口 /api/logs
)

rem 5. 静态页面
curl -s -f -o nul "%BASE%/"
if errorlevel 1 (
  echo [失败] 控制台首页 /
  set FAIL=1
) else (
  echo [通过] 控制台首页 /
)

rem 6. SSE 实时事件流（取 2 秒样本）
curl -s --max-time 2 -o "%TEMP%\ringing-sse-check.txt" "%BASE%/api/system/events/stream?since=0" >nul 2>&1
findstr /c:"data:" "%TEMP%\ringing-sse-check.txt" >nul 2>&1
if errorlevel 1 (
  echo [失败] SSE 事件流 /api/system/events/stream
  set FAIL=1
) else (
  echo [通过] SSE 事件流 /api/system/events/stream
)
del "%TEMP%\ringing-sse-check.txt" >nul 2>&1

echo --------------------------------------------
if %FAIL% EQU 0 (
  echo 自检全部通过。浏览器打开 http://localhost:8080
  echo 空库首次启动门禁默认锁住（第③项无日程），属正常。
) else (
  echo 存在失败项，请查看「考场播音服务」窗口日志。
)
echo ============================================

echo.
echo 自检窗口可直接关闭；服务在独立窗口继续运行。
pause
