$ErrorActionPreference = "Stop"

$binDir = if ($env:MARROW_BIN_DIR) { $env:MARROW_BIN_DIR } else { Join-Path $env:USERPROFILE ".local\bin" }
$localData = if ($env:LOCALAPPDATA) { $env:LOCALAPPDATA } else { Join-Path $env:USERPROFILE ".local\share" }
$sdkDir = if ($env:MARROW_SDK_DIR) { $env:MARROW_SDK_DIR } else { Join-Path $localData "marrow\sdk" }
$libDir = if ($env:MARROW_LIB_DIR) { $env:MARROW_LIB_DIR } else { Join-Path $localData "marrow\lib" }
$dest = Join-Path $binDir "marrow.exe"

$resolvedSdk = [IO.Path]::GetFullPath($sdkDir)
if ([string]::IsNullOrWhiteSpace($sdkDir) -or ($resolvedSdk -eq [IO.Path]::GetPathRoot($resolvedSdk))) {
  Write-Error "Refusing to install SDK into unsafe directory: $sdkDir"
  exit 1
}

$git = Get-Command git -ErrorAction SilentlyContinue
if (-not $git) {
  Write-Error "git was not found on PATH. Install Git first, then re-run this installer."
  exit 1
}

$blood = Get-Command blood -ErrorAction SilentlyContinue
if (-not $blood) {
  Write-Error "The Blood compiler was not found on PATH. Install Blood first, then re-run this installer."
  exit 1
}

$prevBloodEap = $ErrorActionPreference
$ErrorActionPreference = "Continue"
try {
  $bloodVerOut = (& $blood.Source --version 2>&1 | Out-String)
  $bloodVerCode = $LASTEXITCODE
} finally {
  $ErrorActionPreference = $prevBloodEap
}
if ($bloodVerCode -ne 0) {
  Write-Error "error: failed to run 'blood --version' (exit $bloodVerCode)."
  exit 1
}
$bloodVerLine = ($bloodVerOut -split "`r?`n" | Where-Object { $_.Trim().Length -gt 0 } | Select-Object -First 1)
if ($bloodVerLine -and ($bloodVerLine -match '(?:^|\s)v?(\d+)\.(\d+)\.(\d+)')) {
  $bloodMaj = [int]$Matches[1]
  $bloodMin = [int]$Matches[2]
  $bloodPat = [int]$Matches[3]
  $bloodVer = "$bloodMaj.$bloodMin.$bloodPat"
  if ($bloodMaj -eq 0 -and $bloodMin -eq 0 -and $bloodPat -lt 19) {
    Write-Error "error: Blood $bloodVer is too old; Marrow requires Blood >= 0.0.19 (run 'blood update')."
    exit 1
  }
}

New-Item -ItemType Directory -Force $binDir, $libDir | Out-Null

$tmp = Join-Path ([IO.Path]::GetTempPath()) ("marrow-install-" + [guid]::NewGuid().ToString("N").Substring(0, 8))
$db = Join-Path $tmp "db"
$repo = Join-Path $tmp "marrow"
New-Item -ItemType Directory -Force $tmp | Out-Null

try {
  Write-Host "Cloning https://github.com/MarrowMC/marrow.git..."
  & $git.Source clone --quiet --depth 1 https://github.com/MarrowMC/marrow.git $repo
  if ($LASTEXITCODE -ne 0) { throw "git clone failed" }

  Write-Host "Building marrow CLI..."
  Push-Location $repo
  try {
    & $blood.Source --no-color --db $db build cli.main --opt=2 -o $dest
    if ($LASTEXITCODE -ne 0) { throw "blood build cli.main failed" }
  } finally {
    Pop-Location
  }

  Write-Host "Installing SDK and workspace store to $sdkDir..."
  if (Test-Path $sdkDir) {
    Remove-Item -Recurse -Force $sdkDir
  }
  New-Item -ItemType Directory -Force $sdkDir | Out-Null
  foreach ($file in @("workspace.blood", "LICENSE")) {
    $srcFile = Join-Path $repo $file
    if (Test-Path $srcFile) {
      Copy-Item -Force $srcFile (Join-Path $sdkDir $file)
    }
  }
  foreach ($dir in @("packages", "kits", "mods", "examples", "cli", "host")) {
    $srcDir = Join-Path $repo $dir
    if (Test-Path $srcDir) {
      Copy-Item -Recurse -Force $srcDir (Join-Path $sdkDir $dir)
    }
  }
  Get-ChildItem -Path $sdkDir -Directory -Recurse -Filter "build" -ErrorAction SilentlyContinue |
    Remove-Item -Recurse -Force -ErrorAction SilentlyContinue

  Write-Host "Running marrow sdk install into $sdkDir..."
  & $dest sdk install --from $repo --dest $sdkDir
  if ($LASTEXITCODE -ne 0) { throw "marrow sdk install failed" }

  $dllTmp = Join-Path $tmp "marrow.dll"
  $dllDest = Join-Path $libDir "marrow.dll"
  $dllInstalled = $false
  Write-Host "Building native runtime (marrow.dll)..."
  Push-Location $repo
  try {
    & $blood.Source --no-color --db $db build runtime --cdylib --opt=2 -o $dllTmp
    if ($LASTEXITCODE -eq 0 -and (Test-Path $dllTmp)) {
      Copy-Item -Force $dllTmp $dllDest
      $dllInstalled = $true
    } else {
      Write-Warning "Could not build marrow.dll (check C11 toolchain). You can build it later from $sdkDir with: blood build runtime --cdylib --opt=2 -o `"$dllDest`""
    }
  } catch {
    Write-Warning "Could not build marrow.dll: $($_.Exception.Message)"
  } finally {
    Pop-Location
  }

  $agentInstalled = $false
  $javacPath = $null
  foreach ($javaRoot in @($env:MARROW_JDK25_HOME, $env:JAVA_HOME)) {
    if ($javaRoot -and -not $javacPath) {
      $candidate = Join-Path $javaRoot "bin\javac.exe"
      if (Test-Path $candidate) { $javacPath = $candidate }
    }
  }
  if (-not $javacPath) {
    $javacCmd = Get-Command javac -ErrorAction SilentlyContinue
    if ($javacCmd) { $javacPath = $javacCmd.Source }
  }

  $javaMajor = 0
  if ($javacPath) {
    $prevEap = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    try {
      $verLine = (& $javacPath -version 2>&1 | Out-String)
      if ($verLine -match '(\d+)') {
        $javaMajor = [int]$Matches[1]
      }
    } catch {
      $javaMajor = 0
    } finally {
      $ErrorActionPreference = $prevEap
    }
  }

  if ($javaMajor -ge 25) {
    Write-Host "Building unified Java host agent (marrow-agent-core.jar + marrow-bridge-core.jar)..."
    $hostBuild = Join-Path $repo "host\src\build-core.ps1"
    $psExe = (Get-Process -Id $PID).Path
    try {
      & $psExe -NoProfile -ExecutionPolicy Bypass -File $hostBuild
      $builtAgent = Join-Path $repo "host\build\marrow-agent-core.jar"
      $builtBridge = Join-Path $repo "host\build\marrow-bridge-core.jar"
      if ($LASTEXITCODE -eq 0 -and (Test-Path $builtAgent) -and (Test-Path $builtBridge)) {
        Copy-Item -Force $builtAgent (Join-Path $libDir "marrow-agent-core.jar")
        Copy-Item -Force $builtBridge (Join-Path $libDir "marrow-bridge-core.jar")
        $agentInstalled = $true
      } else {
        Write-Warning "Could not build marrow-agent-core.jar and marrow-bridge-core.jar. Build them later with: `"$sdkDir\host\src\build-core.ps1`" and copy host\build\marrow-agent-core.jar and host\build\marrow-bridge-core.jar to `"$libDir`"."
      }
    } catch {
      Write-Warning "Could not build marrow-agent-core.jar and marrow-bridge-core.jar: $($_.Exception.Message)"
    }
  } else {
    $foundDesc = if ($javaMajor -gt 0) { "JDK $javaMajor" } else { "none" }
    Write-Warning "JDK 25 not found (detected: $foundDesc); skipped marrow-agent-core.jar and marrow-bridge-core.jar. Install JDK 25, run `"$sdkDir\host\src\build-core.ps1`", and copy host\build\marrow-agent-core.jar and host\build\marrow-bridge-core.jar to `"$libDir`"."
  }

  $userPath = [Environment]::GetEnvironmentVariable("Path", "User")
  $entries = @()
  if ($userPath) { $entries = $userPath -split ';' | Where-Object { $_ } }
  if (-not ($entries | Where-Object { $_.TrimEnd('\') -ieq $binDir.TrimEnd('\') })) {
    $nextPath = if ($userPath) { "$binDir;$userPath" } else { $binDir }
    [Environment]::SetEnvironmentVariable("Path", $nextPath, "User")
    $env:Path = "$binDir;$env:Path"
    Write-Host "Added $binDir to your user PATH."
  } elseif (-not (($env:Path -split ';') | Where-Object { $_.TrimEnd('\') -ieq $binDir.TrimEnd('\') })) {
    $env:Path = "$binDir;$env:Path"
  }

  $ver = (& $dest --version 2>&1).Trim()
  Write-Host "Installed $ver"
  Write-Host "  CLI: $dest"
  Write-Host "  SDK: $sdkDir"
  Write-Host "  Lib: $libDir (marrow.dll: $(if ($dllInstalled) { 'installed' } else { 'skipped' }), marrow-agent-core.jar + marrow-bridge-core.jar: $(if ($agentInstalled) { 'installed' } else { 'skipped' }))"
  Write-Host "Run 'marrow doctor' to verify your environment."
} finally {
  Remove-Item -Recurse -Force -ErrorAction SilentlyContinue $tmp
}
