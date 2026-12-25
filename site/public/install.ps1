param(
  [ValidateSet("stable", "nightly")]
  [string]$Channel = $(if ($env:MARROW_CHANNEL) { $env:MARROW_CHANNEL } else { "stable" }),
  [string]$Version = $(if ($env:MARROW_VERSION) { $env:MARROW_VERSION } else { "" }),
  [switch]$NoDefault = ($env:MARROW_NO_DEFAULT -eq "1")
)
$ErrorActionPreference = "Stop"

$repoSlug = "MarrowMC/marrow"
$localData = if ($env:LOCALAPPDATA) { $env:LOCALAPPDATA } else { Join-Path $env:USERPROFILE ".local\share" }
$marrowHome = if ($env:MARROW_HOME) { $env:MARROW_HOME } else { Join-Path $localData "marrow" }
$binDir = if ($env:MARROW_BIN_DIR) { $env:MARROW_BIN_DIR } else { Join-Path $env:USERPROFILE ".local\bin" }
$sdkDir = if ($env:MARROW_SDK_DIR) { $env:MARROW_SDK_DIR } else { Join-Path $marrowHome "sdk" }
$libDir = if ($env:MARROW_LIB_DIR) { $env:MARROW_LIB_DIR } else { Join-Path $marrowHome "lib" }
$runtimesDir = Join-Path $marrowHome "runtimes"
$dest = Join-Path $binDir "marrow.exe"

$resolvedSdk = [IO.Path]::GetFullPath($sdkDir)
if ([string]::IsNullOrWhiteSpace($sdkDir) -or ($resolvedSdk -eq [IO.Path]::GetPathRoot($resolvedSdk))) {
  Write-Error "Refusing to install SDK into unsafe directory: $sdkDir"
  exit 1
}

function Assert-Sha256([string]$FilePath, [string]$SumsPath) {
  $base = Split-Path -Leaf $FilePath
  $line = Get-Content $SumsPath | Where-Object { $_ -match ("^[0-9a-fA-F]{64}\s+\*?" + [regex]::Escape($base) + "$") } | Select-Object -First 1
  if (-not $line) { throw "$base missing from SHA256SUMS" }
  $expected = ($line.Trim() -split "\s+")[0].ToLowerInvariant()
  $actual = (Get-FileHash -Algorithm SHA256 -Path $FilePath).Hash.ToLowerInvariant()
  if ($actual -ne $expected) { throw "SHA-256 mismatch for ${base}: expected $expected, got $actual" }
}

function Ensure-UserPath([string]$Dir) {
  $userPath = [Environment]::GetEnvironmentVariable("Path", "User")
  $entries = if ($userPath) { @($userPath -split ";" | Where-Object { $_ }) } else { @() }
  if (-not ($entries | Where-Object { $_.TrimEnd("\") -ieq $Dir.TrimEnd("\") })) {
    $next = if ($userPath) { "$Dir;$userPath" } else { $Dir }
    [Environment]::SetEnvironmentVariable("Path", $next, "User")
    Write-Host "Added $Dir to your user PATH."
  }
  if (-not (($env:Path -split ";") | Where-Object { $_.TrimEnd("\") -ieq $Dir.TrimEnd("\") })) {
    $env:Path = "$Dir;$env:Path"
  }
}

$tmp = Join-Path ([IO.Path]::GetTempPath()) ("marrow-install-" + [guid]::NewGuid().ToString("N").Substring(0, 8))
New-Item -ItemType Directory -Force $tmp | Out-Null

try {
  if ($Channel -ne "nightly") {
    if ($Version) {
      $tag = if ($Version.StartsWith("v")) { $Version } else { "v$Version" }
    } else {
      $rel = Invoke-RestMethod -Uri "https://api.github.com/repos/$repoSlug/releases/latest" -Headers @{ "User-Agent" = "marrow-installer" }
      $tag = $rel.tag_name
      if (-not $tag) { throw "Could not resolve latest stable release from $repoSlug." }
    }
    $ver = $tag.TrimStart("v")
    $baseUrl = "https://github.com/$repoSlug/releases/download/$tag"
    $bundle = "marrow-$tag-windows-x86_64.zip"
    $sdkArc = "marrow-sdk-$tag.zip"
    $sums = Join-Path $tmp "SHA256SUMS"

    Write-Host "Downloading Marrow $tag (windows-x86_64, channel=$Channel)..."
    Invoke-WebRequest -UseBasicParsing -Uri "$baseUrl/SHA256SUMS" -OutFile $sums
    try {
      Invoke-WebRequest -UseBasicParsing -Uri "$baseUrl/$bundle" -OutFile (Join-Path $tmp $bundle)
    } catch {
      throw "Prebuilt $bundle is not available for $tag. To build from source instead, run with `$env:MARROW_CHANNEL='nightly'."
    }
    foreach ($f in @("marrow-agent-core.jar", "marrow-bridge-core.jar", $sdkArc, "release.json")) {
      Invoke-WebRequest -UseBasicParsing -Uri "$baseUrl/$f" -OutFile (Join-Path $tmp $f)
    }
    foreach ($f in @($bundle, "marrow-agent-core.jar", "marrow-bridge-core.jar", $sdkArc, "release.json")) {
      Assert-Sha256 (Join-Path $tmp $f) $sums
    }

    $rtDir = Join-Path $runtimesDir $ver
    if (Test-Path $rtDir) { Remove-Item -Recurse -Force $rtDir }
    New-Item -ItemType Directory -Force (Join-Path $rtDir "bin"), (Join-Path $rtDir "lib"), (Join-Path $rtDir "sdk") | Out-Null
    Expand-Archive -Path (Join-Path $tmp $bundle) -DestinationPath $rtDir -Force
    Expand-Archive -Path (Join-Path $tmp $sdkArc) -DestinationPath (Join-Path $rtDir "sdk") -Force
    Copy-Item -Force (Join-Path $tmp "marrow-agent-core.jar") (Join-Path $rtDir "lib\marrow-agent-core.jar")
    Copy-Item -Force (Join-Path $tmp "marrow-bridge-core.jar") (Join-Path $rtDir "lib\marrow-bridge-core.jar")
    Copy-Item -Force (Join-Path $tmp "release.json") (Join-Path $rtDir "release.json")

    if (-not $NoDefault) {
      New-Item -ItemType Directory -Force $binDir, $libDir | Out-Null
      Copy-Item -Force (Join-Path $rtDir "bin\marrow.exe") $dest
      Copy-Item -Force (Join-Path $rtDir "lib\*") $libDir
      if (Test-Path $sdkDir) { Remove-Item -Recurse -Force $sdkDir }
      Copy-Item -Recurse -Force (Join-Path $rtDir "sdk") $sdkDir
      Ensure-UserPath $binDir
    }

    $verOut = (& (Join-Path $rtDir "bin\marrow.exe") --version 2>&1).Trim()
    Write-Host "Installed $verOut (Minecraft 26.4.1, JDK 25)"
    Write-Host "  Runtime: $rtDir"
    if (-not $NoDefault) { Write-Host "  Default: $dest" }
    Write-Host "Run 'marrow doctor' to verify your environment."
    return
  }

  # Opt-in nightly channel: build from main HEAD
  $git = Get-Command git -ErrorAction SilentlyContinue
  $blood = Get-Command blood -ErrorAction SilentlyContinue
  if (-not $git -or -not $blood) { throw "Both 'git' and 'blood' (>= 0.0.23) are required for -Channel nightly." }
  $repo = Join-Path $tmp "marrow"
  $db = Join-Path $tmp "db"
  $rtDir = Join-Path $runtimesDir "nightly"
  if (Test-Path $rtDir) { Remove-Item -Recurse -Force $rtDir }
  New-Item -ItemType Directory -Force (Join-Path $rtDir "bin"), (Join-Path $rtDir "lib"), (Join-Path $rtDir "sdk"), $binDir, $libDir | Out-Null

  Write-Host "Cloning https://github.com/$repoSlug.git (nightly)..."
  & $git.Source clone --quiet --depth 1 "https://github.com/$repoSlug.git" $repo
  if ($LASTEXITCODE -ne 0) { throw "git clone failed" }
  Push-Location $repo
  try {
    & $blood.Source --no-color --db $db build cli.main --opt=2 -o (Join-Path $rtDir "bin\marrow.exe")
    if ($LASTEXITCODE -ne 0) { throw "blood build cli.main failed" }
    & $blood.Source --no-color --db $db build runtime --cdylib --opt=2 -o (Join-Path $rtDir "lib\marrow.dll")
    if ($LASTEXITCODE -ne 0) { Write-Warning "Could not build marrow.dll (check C11 toolchain)." }
  } finally {
    Pop-Location
  }
  foreach ($f in @("workspace.blood", "LICENSE")) {
    if (Test-Path (Join-Path $repo $f)) { Copy-Item -Force (Join-Path $repo $f) (Join-Path $rtDir "sdk\$f") }
  }
  foreach ($d in @("packages", "kits", "examples", "cli", "host")) {
    if (Test-Path (Join-Path $repo $d)) { Copy-Item -Recurse -Force (Join-Path $repo $d) (Join-Path $rtDir "sdk\$d") }
  }
  Get-ChildItem -Path (Join-Path $rtDir "sdk") -Directory -Recurse -Filter "build" -ErrorAction SilentlyContinue | Remove-Item -Recurse -Force -ErrorAction SilentlyContinue
  & (Join-Path $rtDir "bin\marrow.exe") sdk install --from $repo --dest (Join-Path $rtDir "sdk")
  if (-not $NoDefault) {
    Copy-Item -Force (Join-Path $rtDir "bin\marrow.exe") $dest
    Copy-Item -Force (Join-Path $rtDir "lib\*") $libDir -ErrorAction SilentlyContinue
    if (Test-Path $sdkDir) { Remove-Item -Recurse -Force $sdkDir }
    Copy-Item -Recurse -Force (Join-Path $rtDir "sdk") $sdkDir
    Ensure-UserPath $binDir
  }
  Write-Host "Installed nightly $((& (Join-Path $rtDir 'bin\marrow.exe') --version 2>&1).Trim()) -> $rtDir"
} finally {
  Remove-Item -Recurse -Force -ErrorAction SilentlyContinue $tmp
}