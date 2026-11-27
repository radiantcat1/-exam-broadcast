# 考场播音系统 - 终端启动脚本（由 start-agent.bat 调用，不要单独双击）
# 修改配置只改下面三行，改完保存即可

$HOST_URL = "http://192.168.1.10:8080"   # 主机地址，必须是主机的真实局域网 IP；本机演示改成 127.0.0.1
   # 主机地址，必须是主机的真实局域网 IP
$MACHINE  = "A01"                        # 终端编号，每台机器必须不一样
$ROOM     = "第1考场"                     # 考场名，只是显示用

# ==================================================

$MinJava = 24
$Jar = Join-Path $PSScriptRoot "exam-broadcast-0.1.0-SNAPSHOT-agent.jar"

function Pause-AnyKey {
    Write-Host ""
    Write-Host "按任意键关闭窗口..."
    $null = Read-Host
}

Write-Host "============================================"
Write-Host "  考场播音系统 - 终端 agent"
Write-Host "============================================"
Write-Host ""

if (-not (Test-Path -LiteralPath $Jar)) {
    Write-Host "[错误] 未找到 exam-broadcast-0.1.0-SNAPSHOT-agent.jar，请把它放到本脚本同目录。"
    Pause-AnyKey
    exit 0
}

function Get-JavaInfo {
    param([string]$Exe)
    try {
        $text = (& $Exe -version 2>&1 | Out-String)
    } catch {
        return $null
    }
    if ($text -match 'version\s+"?([0-9][0-9._]*)') {
        $ver = $Matches[1]
        $major = 0
        if ($ver -match '^1\.([0-9]+)') { $major = [int]$Matches[1] } else { $major = [int]($ver -split '\.')[0] }
        return [pscustomobject]@{ Path = $Exe; Version = $ver; Major = $major }
    }
    return $null
}

$candidates = New-Object System.Collections.ArrayList
$cmd = Get-Command java -ErrorAction SilentlyContinue
if ($cmd) { [void]$candidates.Add($cmd.Source) }
if ($env:JAVA_HOME) { [void]$candidates.Add((Join-Path $env:JAVA_HOME "bin\java.exe")) }

$patterns = @(
    "C:\Program Files\Java\jdk*\bin\java.exe",
    "C:\Program Files\Java\jre*\bin\java.exe",
    "C:\Program Files\Eclipse Adoptium\jdk*\bin\java.exe",
    "C:\Program Files\Microsoft\jdk*\bin\java.exe",
    "C:\Program Files\Amazon Corretto\jdk*\bin\java.exe",
    "C:\Program Files\Zulu\zulu*\bin\java.exe",
    "C:\Program Files\BellSoft\LibericaJDK*\bin\java.exe",
    "C:\Program Files\SapMachine\jdk*\bin\java.exe",
    "C:\Program Files\Android\Android Studio\jbr\bin\java.exe",
    "C:\Program Files\Huawei\DevEco Studio\jbr\bin\java.exe",
    "C:\Program Files\Common Files\Oracle\Java\javapath\java.exe",
    "$env:LOCALAPPDATA\Programs\Java\jdk*\bin\java.exe"
)
foreach ($p in $patterns) {
    Get-ChildItem -Path $p -ErrorAction SilentlyContinue | ForEach-Object { [void]$candidates.Add($_.FullName) }
}

$javaInfo = $null
$seen = @()
foreach ($c in $candidates) {
    if ([string]::IsNullOrWhiteSpace($c)) { continue }
    if (-not (Test-Path -LiteralPath $c)) { continue }
    if ($seen -contains $c) { continue }
    $seen += $c
    $info = Get-JavaInfo -Exe $c
    if ($null -eq $info) { continue }
    if ($info.Major -ge $MinJava) { $javaInfo = $info; break }
}

if ($null -eq $javaInfo) {
    Write-Host "[错误] 没找到 Java $MinJava 或更高版本，终端无法启动。"
    if ($seen.Count -gt 0) {
        Write-Host "        本机检测到的 java："
        foreach ($c in $seen) {
            $i = Get-JavaInfo -Exe $c
            if ($null -ne $i) { Write-Host ("          {0}  ->  {1}" -f $i.Version, $c) }
        }
    } else {
        Write-Host "        本机没有找到任何 java.exe。"
    }
    Write-Host ""
    Write-Host "        这个 agent 是 Java 24 编译的，JDK 17 / 21 都会报"
    Write-Host "        UnsupportedClassVersionError，必须装 JDK 24 以上（推荐 25）。"
    Write-Host "        装好后重开一个窗口，输入 java -version 确认版本号。"
    Pause-AnyKey
    exit 0
}

Write-Host "主机：$HOST_URL"
Write-Host "终端：$MACHINE  $ROOM"
Write-Host "Java：$($javaInfo.Version)  ($($javaInfo.Path))"
Write-Host ""
Write-Host "窗口保持打开即为在线；停止：按 Ctrl+C"
Write-Host ""

& $javaInfo.Path "-Dfile.encoding=UTF-8" -jar $Jar --host $HOST_URL --machine $MACHINE --name $MACHINE --room $ROOM --poll-ms 1000

Write-Host ""
Pause-AnyKey
exit 0
