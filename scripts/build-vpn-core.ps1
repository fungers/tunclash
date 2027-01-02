param(
    [string]$Version = ""
)

$ErrorActionPreference = "Stop"

$Root = (Resolve-Path (Join-Path $PSScriptRoot "..")).Path
$CoreDir = Join-Path $Root "vpn-core"
$OutDir = Join-Path $Root "Android\vpn-core\libs"
$OutAar = Join-Path $OutDir "mihomo-vpn.aar"

if ([string]::IsNullOrWhiteSpace($Version)) {
    $verFile = Join-Path $Root "Android\app\src\main\assets\core.version"
    if (Test-Path $verFile) {
        $Version = "v" + (Get-Content $verFile -Raw).Trim()
    } else {
        $Version = "v1.19.36"
    }
}

$GoExe = (Get-Command go -ErrorAction SilentlyContinue | Select-Object -ExpandProperty Source)
if (-not $GoExe) {
    foreach ($cand in @("D:\software\go\bin\go.exe", "C:\Program Files\Go\bin\go.exe", "C:\Go\bin\go.exe")) {
        if (Test-Path $cand) { $GoExe = $cand; break }
    }
}
if (-not $GoExe) { throw "go.exe not found. Please install Go or add it to PATH." }
$GoBin = Split-Path $GoExe -Parent

$JavaHome = $env:JAVA_HOME
if (-not $JavaHome -or -not (Test-Path (Join-Path $JavaHome "bin\javac.exe"))) {
    foreach ($cand in @("D:\software\Java17\jdk-17.0.12_windows-x64_bin", "C:\Program Files\Android\Android Studio\jbr")) {
        if (Test-Path (Join-Path $cand "bin\javac.exe")) { $JavaHome = $cand; break }
    }
}
if (-not $JavaHome) { throw "JAVA_HOME with javac.exe not found." }

$Sdk = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } elseif ($env:ANDROID_SDK_ROOT) { $env:ANDROID_SDK_ROOT } else { "D:\software\Android" }
if (-not (Test-Path $Sdk)) { throw "Android SDK not found at $Sdk" }

$Ndk = $env:ANDROID_NDK_HOME
if (-not $Ndk -and (Test-Path (Join-Path $Sdk "ndk"))) {
    $Ndk = (Get-ChildItem (Join-Path $Sdk "ndk") -Directory |
        Where-Object { Test-Path (Join-Path $_.FullName "meta\platforms.json") } |
        Sort-Object Name |
        Select-Object -Last 1).FullName
}
if (-not $Ndk -or -not (Test-Path (Join-Path $Ndk "meta\platforms.json"))) {
    throw "Valid Android NDK (with meta\platforms.json) not found under $Sdk\ndk"
}

$ToolsDir = Join-Path ([System.IO.Path]::GetTempPath()) ("fhclash-gomobile-" + [guid]::NewGuid().ToString("N"))
New-Item -ItemType Directory -Force -Path $ToolsDir | Out-Null
New-Item -ItemType Directory -Force -Path $OutDir | Out-Null

try {
    $env:PATH = "$ToolsDir;$GoBin;$JavaHome\bin;$env:PATH"
    $env:JAVA_HOME = $JavaHome
    $env:ANDROID_HOME = $Sdk
    $env:ANDROID_NDK_HOME = $Ndk

    Push-Location $CoreDir
    try {
        Write-Host "==> Building gomobile & gobind tools"
        & $GoExe build -o "$ToolsDir\" golang.org/x/mobile/cmd/gomobile golang.org/x/mobile/cmd/gobind
        if ($LASTEXITCODE -ne 0) { throw "Failed to build gomobile/gobind" }

        Write-Host "==> Binding vpn-core (mihomo $Version) for android/arm64"
        $gomobileExe = Join-Path $ToolsDir "gomobile.exe"
        $bindArgs = @(
            "bind",
            "-trimpath",
            "-target=android/arm64",
            "-androidapi=26",
            "-javapkg=com.mihomo.tproxy.vpn.bridge",
            "-tags=with_gvisor,cmfa",
            "-ldflags=-s -w -X github.com/metacubex/mihomo/constant.Version=$Version",
            "-o", $OutAar,
            "."
        )
        & $gomobileExe @bindArgs
        if ($LASTEXITCODE -ne 0) { throw "gomobile bind failed" }
    } finally {
        Pop-Location
    }
    $sizeMb = [math]::Round((Get-Item $OutAar).Length / 1MB, 2)
    Write-Host "done: ${sizeMb} MB -> $OutAar"
} finally {
    Remove-Item -Recurse -Force $ToolsDir -ErrorAction SilentlyContinue
}
