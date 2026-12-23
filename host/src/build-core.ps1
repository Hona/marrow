param(
    [Alias("jni-only")]
    [switch]$JniOnly
)

$ErrorActionPreference = "Stop"

if ($env:MARROW_JNI_ONLY -eq "1") {
    $JniOnly = $true
}

$SrcDir = $PSScriptRoot
$HostDir = Split-Path -Parent $SrcDir
$RepoRoot = Split-Path -Parent $HostDir
$BuildDir = Join-Path $HostDir "build"

# "java -version" and JDK 8 "javac -version" print to stderr. Under "Stop", Windows
# PowerShell 5.1 turns redirected native stderr into a terminating error, so read
# the banner under "Continue".
function Get-VersionText([string]$Exe) {
    $ErrorActionPreference = "Continue"
    return (& $Exe -version 2>&1 | ForEach-Object { "$_" } | Out-String)
}

function Get-JdkInfo([string]$BinDir) {
    if (-not $BinDir) { return $null }
    $javac = Join-Path $BinDir "javac.exe"
    $jar = Join-Path $BinDir "jar.exe"
    $java = Join-Path $BinDir "java.exe"
    if (-not ((Test-Path $javac) -and (Test-Path $jar) -and (Test-Path $java))) { return $null }
    $ver = Get-VersionText $javac
    if (-not ($ver -match 'javac\s+([0-9][^\s]*)')) { return $null }
    $raw = $Matches[1].Trim()
    $major = 0
    if ($raw -match '^1\.([0-9]+)') {
        $major = [int]$Matches[1]
    } elseif ($raw -match '^([0-9]+)') {
        $major = [int]$Matches[1]
    }
    if ($major -lt 8) { return $null }
    return @{ Bin = $BinDir; Major = $major; Raw = $raw }
}

function Find-Jdk25Info {
    $candidates = New-Object System.Collections.Generic.List[string]
    if ($env:MARROW_JDK25_HOME) { $candidates.Add((Join-Path $env:MARROW_JDK25_HOME "bin")) }
    if ($env:MARROW_JDK_HOME) { $candidates.Add((Join-Path $env:MARROW_JDK_HOME "bin")) }
    if ($env:JAVA_HOME) { $candidates.Add((Join-Path $env:JAVA_HOME "bin")) }
    $prismRoot = if ($env:MARROW_PRISM_DIR) { $env:MARROW_PRISM_DIR } elseif ($env:APPDATA) { Join-Path $env:APPDATA "PrismLauncher" } else { "" }
    if ($prismRoot) {
        $candidates.Add((Join-Path $prismRoot "java\java-runtime-epsilon\bin"))
    }
    foreach ($base in @($env:ProgramFiles, $env:LOCALAPPDATA)) {
        if (-not $base) { continue }
        foreach ($vendor in @("Eclipse Adoptium", "Microsoft", "Java", "Zulu", "BellSoft", "Programs\Eclipse Adoptium", "Programs\Microsoft")) {
            $dir = Join-Path $base $vendor
            if (Test-Path $dir) {
                Get-ChildItem -Path $dir -Directory -Filter "jdk-25*" -ErrorAction SilentlyContinue | ForEach-Object {
                    $candidates.Add((Join-Path $_.FullName "bin"))
                }
            }
        }
    }
    foreach ($c in $candidates) {
        $info = Get-JdkInfo $c
        if ($info -and $info.Major -ge 25) { return $info }
    }
    $pathJavac = Get-Command javac -ErrorAction SilentlyContinue
    if ($pathJavac) {
        $bin = Split-Path -Parent $pathJavac.Source
        $info = Get-JdkInfo $bin
        if ($info -and $info.Major -ge 25) { return $info }
    }
    return $null
}

function Find-FallbackJdkInfo {
    $candidates = New-Object System.Collections.Generic.List[string]
    if ($env:MARROW_JDK_HOME) { $candidates.Add((Join-Path $env:MARROW_JDK_HOME "bin")) }
    if ($env:JAVA_HOME) { $candidates.Add((Join-Path $env:JAVA_HOME "bin")) }
    $prismRoot = if ($env:MARROW_PRISM_DIR) { $env:MARROW_PRISM_DIR } elseif ($env:APPDATA) { Join-Path $env:APPDATA "PrismLauncher" } else { "" }
    if ($prismRoot) {
        foreach ($rt in @("java-runtime-delta", "java-runtime-gamma", "java-runtime-beta", "java-runtime-alpha", "jre-legacy")) {
            $candidates.Add((Join-Path $prismRoot "java\$rt\bin"))
        }
    }
    $pathJavac = Get-Command javac -ErrorAction SilentlyContinue
    if ($pathJavac) {
        $candidates.Add((Split-Path -Parent $pathJavac.Source))
    }
    foreach ($base in @($env:ProgramFiles, $env:LOCALAPPDATA)) {
        if (-not $base) { continue }
        foreach ($vendor in @("Eclipse Adoptium", "Microsoft", "Java", "Zulu", "BellSoft", "Amazon Corretto", "Programs\Eclipse Adoptium", "Programs\Microsoft")) {
            $dir = Join-Path $base $vendor
            if (Test-Path $dir) {
                Get-ChildItem -Path $dir -Directory -Filter "jdk*" -ErrorAction SilentlyContinue | Sort-Object Name -Descending | ForEach-Object {
                    $candidates.Add((Join-Path $_.FullName "bin"))
                }
            }
        }
    }
    if ($env:MARROW_JDK25_HOME) { $candidates.Add((Join-Path $env:MARROW_JDK25_HOME "bin")) }
    if ($prismRoot) {
        $candidates.Add((Join-Path $prismRoot "java\java-runtime-epsilon\bin"))
    }
    foreach ($c in $candidates) {
        $info = Get-JdkInfo $c
        if ($info) { return $info }
    }
    return $null
}

function Find-Java8Exe {
    $candidates = New-Object System.Collections.Generic.List[string]
    if ($env:MARROW_JAVA8_HOME) { $candidates.Add((Join-Path $env:MARROW_JAVA8_HOME "bin\java.exe")) }
    if ($env:JAVA8_HOME) { $candidates.Add((Join-Path $env:JAVA8_HOME "bin\java.exe")) }
    $prismRoot = if ($env:MARROW_PRISM_DIR) { $env:MARROW_PRISM_DIR } elseif ($env:APPDATA) { Join-Path $env:APPDATA "PrismLauncher" } else { "" }
    if ($prismRoot) {
        $candidates.Add((Join-Path $prismRoot "java\jre-legacy\bin\java.exe"))
        $candidates.Add((Join-Path $prismRoot "java\java-runtime-alpha\bin\java.exe"))
    }
    foreach ($tmpBase in @($env:TEMP, $(if ($env:LOCALAPPDATA) { Join-Path $env:LOCALAPPDATA "Temp" } else { "" }))) {
        if (-not $tmpBase) { continue }
        $ocTmp = Join-Path $tmpBase "opencode"
        if (Test-Path $ocTmp) {
            Get-ChildItem -Path $ocTmp -Directory -Filter "jre8*" -ErrorAction SilentlyContinue | ForEach-Object {
                $candidates.Add((Join-Path $_.FullName "bin\java.exe"))
                Get-ChildItem -Path $_.FullName -Directory -Filter "jre1.8*" -ErrorAction SilentlyContinue | ForEach-Object {
                    $candidates.Add((Join-Path $_.FullName "bin\java.exe"))
                }
            }
        }
    }
    foreach ($base in @($env:ProgramFiles, ${env:ProgramFiles(x86)}, $env:LOCALAPPDATA)) {
        if (-not $base) { continue }
        foreach ($vendor in @("Eclipse Adoptium", "Java", "Zulu", "BellSoft", "Amazon Corretto")) {
            $dir = Join-Path $base $vendor
            if (Test-Path $dir) {
                Get-ChildItem -Path $dir -Directory -ErrorAction SilentlyContinue | Where-Object { $_.Name -match '^(jdk|jre)-?(1\.)?8' } | ForEach-Object {
                    $candidates.Add((Join-Path $_.FullName "bin\java.exe"))
                }
            }
        }
    }
    foreach ($c in $candidates) {
        if ($c -and (Test-Path $c)) {
            $ver = Get-VersionText $c
            if ($ver -match 'version\s+"1\.8\.') { return $c }
        }
    }
    return $null
}

function Find-BloodExe([string]$Root) {
    if ($env:MARROW_BLOOD -and (Test-Path -Path $env:MARROW_BLOOD -PathType Leaf)) {
        return $env:MARROW_BLOOD
    }
    $roots = New-Object System.Collections.Generic.List[string]
    if ($Root) {
        $roots.Add($Root)
        $dotGit = Join-Path $Root ".git"
        if (Test-Path -Path $dotGit -PathType Leaf) {
            $line = ([IO.File]::ReadAllText($dotGit, [Text.Encoding]::UTF8)).Trim()
            if ($line.StartsWith("gitdir:")) {
                $rawGitDir = $line.Substring(7).Trim()
                $gitDir = [IO.Path]::GetFullPath([IO.Path]::Combine($Root, $rawGitDir))
                $commonFile = Join-Path $gitDir "commondir"
                if (Test-Path -Path $commonFile -PathType Leaf) {
                    $rel = ([IO.File]::ReadAllText($commonFile, [Text.Encoding]::UTF8)).Trim()
                    $commonDir = [IO.Path]::GetFullPath([IO.Path]::Combine($gitDir, $rel))
                    $parent = Split-Path -Parent $commonDir
                    if ($parent) { $roots.Add($parent) }
                }
            }
        }
    }
    foreach ($r in $roots) {
        foreach ($rel in @(".toolchain\blood-win\bin\blood.exe", ".toolchain\blood\blood", ".toolchain\blood\bin\blood")) {
            $c = Join-Path $r $rel
            if (Test-Path -Path $c -PathType Leaf) { return $c }
        }
    }
    $pathBlood = Get-Command blood -ErrorAction SilentlyContinue
    if ($pathBlood -and $pathBlood.Source -and (Test-Path -Path $pathBlood.Source -PathType Leaf)) {
        return $pathBlood.Source
    }
    return $null
}

Push-Location -LiteralPath $RepoRoot
try {
    $JdkInfo = $null
    $BuildFfm = $false
    $UsedFallback = $false
    if ($JniOnly) {
        $JdkInfo = Find-FallbackJdkInfo
        if (-not $JdkInfo) {
            throw "No JDK 8+ found for -JniOnly build. Set MARROW_JDK_HOME, JAVA_HOME, or MARROW_JDK25_HOME."
        }
    } else {
        $JdkInfo = Find-Jdk25Info
        if ($JdkInfo) {
            $BuildFfm = $true
        } else {
            $JdkInfo = Find-FallbackJdkInfo
            if (-not $JdkInfo) {
                throw "No JDK 8+ found. Set MARROW_JDK25_HOME (preferred, JDK 25 for FFM+JNI), MARROW_JDK_HOME, or JAVA_HOME."
            }
            $UsedFallback = $true
        }
    }
    $JdkBin = $JdkInfo.Bin
    $JdkMajor = $JdkInfo.Major
    $JdkVer = $JdkInfo.Raw
    $Javac = Join-Path $JdkBin "javac.exe"
    $Java = Join-Path $JdkBin "java.exe"
    $Jar = Join-Path $JdkBin "jar.exe"
    if ($BuildFfm) {
        Write-Output "[build-core] JDK ${JdkMajor}: $JdkBin"
    } else {
        Write-Output "[build-core] JDK ${JdkVer}: $JdkBin (JNI-only)"
    }

    # Static hygiene gate (zero LOC golf cap).
    $AllSrc = @(Get-ChildItem -Path $SrcDir -Recurse -File)
    foreach ($f in $AllSrc) {
        $raw = [IO.File]::ReadAllText($f.FullName, [Text.Encoding]::UTF8)
        if ($raw.IndexOf([char]0x2014) -ge 0) {
            throw "Hygiene failure: U+2014 em dash found in $($f.FullName)"
        }
        if ($f.Extension -eq ".java") {
            if ($raw -match 'catch\s*\(\s*Throwable\s+\w+\s*\)\s*\{\s*\}') {
                throw "Hygiene failure: empty catch (Throwable) block in $($f.FullName)"
            }
            if ($raw -match '[A-Za-z]:\\Users\\') {
                throw "Hygiene failure: hardcoded user path in $($f.FullName)"
            }
        }
        if ($f.Name -eq "build-core.ps1" -or $f.Name -eq "build-core.sh") {
            if ($raw.IndexOf("`r") -ge 0) {
                throw "Hygiene failure: CRLF line ending found in $($f.FullName)"
            }
        }
    }

    # Clean only core artifacts so legacy host/build outputs remain untouched.
    $BridgeClasses = Join-Path $BuildDir "core-classes-bridge"
    $AgentClasses = Join-Path $BuildDir "core-classes-agent"
    $Agent25Classes = Join-Path $AgentClasses "META-INF\versions\25"
    $TestClasses = Join-Path $BuildDir "core-classes-test"
    $BridgeJar = Join-Path $BuildDir "marrow-bridge-core.jar"
    $AgentJar = Join-Path $BuildDir "marrow-agent-core.jar"
    $Manifest = Join-Path $BuildDir "core-MANIFEST.MF"

    foreach ($p in @($BridgeClasses, $AgentClasses, $TestClasses, $BridgeJar, $AgentJar, $Manifest)) {
        if (Test-Path $p) { Remove-Item -Recurse -Force $p }
    }
    New-Item -ItemType Directory -Force -Path $BridgeClasses, (Join-Path $AgentClasses "META-INF"), $TestClasses | Out-Null
    [string[]]$Javac8Flags = @("-source", "8", "-target", "8", "-Xlint:all,-options", "-Werror")
    if ($JdkMajor -ge 9) {
        $Javac8Flags = @("--release", "8", "-Xlint:all,-options", "-Werror")
    }

    # 1. Compile marrow-bridge-core.jar (Java 8 bytecode, java.base only).
    $BridgeSrc = @(Get-ChildItem -Path (Join-Path $SrcDir "bridge") -Recurse -Filter "*.java" | Sort-Object FullName | Select-Object -ExpandProperty FullName)
    & $Javac @Javac8Flags -d $BridgeClasses @BridgeSrc
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
    if ($JdkMajor -ge 9) {
        & $Jar --create --file $BridgeJar -C $BridgeClasses .
        if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
        & $Jar --validate --file $BridgeJar
        if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
    } else {
        & $Jar cf $BridgeJar -C $BridgeClasses .
        if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
    }

    # 2. Compile base hostcore classes (Java 8 bytecode).
    $Main8Src = @(Get-ChildItem -Path (Join-Path $SrcDir "main\java") -Recurse -Filter "*.java" | Sort-Object FullName | Select-Object -ExpandProperty FullName)
    & $Javac @Javac8Flags -cp $BridgeJar -d $AgentClasses @Main8Src
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

    # 3. Compile Java 25 FFM overlay into META-INF/versions/25 (--release 25) when building with JDK 25+.
    if ($BuildFfm) {
        New-Item -ItemType Directory -Force -Path $Agent25Classes | Out-Null
        $Main25Src = @(Get-ChildItem -Path (Join-Path $SrcDir "main\java25") -Recurse -Filter "*.java" | Sort-Object FullName | Select-Object -ExpandProperty FullName)
        & $Javac --release 25 -Xlint:all -Werror -cp "$BridgeJar;$AgentClasses" -d $Agent25Classes @Main25Src
        if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
    }

    # 4. Package marrow-agent-core.jar and validate it (JDK 9+).
    Copy-Item $BridgeJar (Join-Path $AgentClasses "META-INF\marrow-bridge-core.jar")
    $ManifestLines = New-Object System.Collections.Generic.List[string]
    $ManifestLines.Add("Manifest-Version: 1.0")
    if ($BuildFfm) {
        $ManifestLines.Add("Multi-Release: true")
    }
    $ManifestLines.Add("Premain-Class: com.marrow.hostcore.HostCoreAgent")
    $ManifestLines.Add("Agent-Class: com.marrow.hostcore.HostCoreAgent")
    $ManifestLines.Add("Main-Class: com.marrow.hostcore.HostCoreAgent")
    $ManifestLines.Add("Boot-Class-Path: marrow-bridge-core.jar")
    $ManifestLines.Add("Class-Path: marrow-bridge-core.jar")
    $ManifestLines.Add("Enable-Native-Access: ALL-UNNAMED")
    $ManifestLines.Add("")
    $ManifestLines.Add("")
    [IO.File]::WriteAllText($Manifest, ($ManifestLines -join "`n"), (New-Object Text.ASCIIEncoding))
    if ($JdkMajor -ge 9) {
        & $Jar --create --file $AgentJar --manifest $Manifest -C $AgentClasses .
        if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
        & $Jar --validate --file $AgentJar
        if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
    } else {
        & $Jar cfm $AgentJar $Manifest -C $AgentClasses .
        if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
    }
    if ($UsedFallback) {
        Write-Output "[build-core] WARNING: JDK 25 not found (using JDK $JdkVer); built JNI-only host JARs without META-INF/versions/25 FFM overlay."
    } elseif (-not $BuildFfm) {
        Write-Output "[build-core] WARNING: JNI-only mode requested (using JDK $JdkVer); built JNI-only host JARs without META-INF/versions/25 FFM overlay."
    }

    # 5. Compile all 41 hostcore test suites (Java 8 bytecode).
    $TestSrc = @(Get-ChildItem -Path (Join-Path $SrcDir "test") -Recurse -Filter "*.java" | Sort-Object FullName | Select-Object -ExpandProperty FullName)
    & $Javac @Javac8Flags -cp "$BridgeJar;$AgentJar" -d $TestClasses @TestSrc
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

    $Suites = @(
        "com.marrow.hostcore.HostCoreRingTest",
        "com.marrow.hostcore.SymbolTableTest",
        "com.marrow.hostcore.PatcherV2Test",
        "com.marrow.hostcore.McptLowererTest",
        "com.marrow.hostcore.EventAndComponentTest",
        "com.marrow.hostcore.McComponentSerializersTest",
        "com.marrow.hostcore.ProxyHelpersTest",
        "com.marrow.hostcore.ProxyFactoryTest",
        "com.marrow.hostcore.ProxyEntityFactoryTest",
        "com.marrow.hostcore.InputDpiSyncTest",
        "com.marrow.hostcore.VesselAotRuntimeTest",
        "com.marrow.hostcore.VesselRuntimeTest",
        "com.marrow.hostcore.VesselPatchHooksTest",
        "com.marrow.hostcore.VesselConfigBridgeTest",
        "com.marrow.hostcore.VesselChunkIoTest",
        "com.marrow.hostcore.VesselStartupAccelTest",
        "com.marrow.hostcore.VesselCullBridgeTest",
        "com.marrow.hostcore.VesselHudCacheBridgeTest",
        "com.marrow.hostcore.VesselSimIoBridgeTest",
        "com.marrow.hostcore.VesselMmdl2ExporterTest",
        "com.marrow.hostcore.VesselChunkRenderDriverTest",
        "com.marrow.hostcore.VesselPerfBenchTest",
        "com.marrow.hostcore.VesselServerAccelTest",
        "com.marrow.hostcore.VesselLightSimTest",
        "com.marrow.hostcore.VesselSuiteTest",
        "com.marrow.hostcore.VirtualPackV2Test",
        "com.marrow.hostcore.CreativeTabBridgeTest",
        "com.marrow.hostcore.VanillaJeiTransferBridgeTest",
        "com.marrow.hostcore.VanillaPortBusBridgeTest",
        "com.marrow.hostcore.VanillaRegistryCatalogTest",
        "com.marrow.hostcore.ShaderGbufferBridgeTest",
        "com.marrow.hostcore.ShaderShadowPassDriverTest",
        "com.marrow.hostcore.NativeShaderBridgeTest",
        "com.marrow.hostcore.MinecraftAdapter17Test",
        "com.marrow.hostcore.MinecraftAdapter21Test",
        "com.marrow.hostcore.MinecraftAdapter26Test",
        "com.marrow.hostcore.HostWorldActionsTest",
        "com.marrow.hostcore.HostCoreRuntimeTest",
        "com.marrow.hostcore.HostCoreIntegrationTest",
        "com.marrow.hostcore.HostCoreLifecycleStressTest",
        "com.marrow.hostcore.CrossLangWireTest"
    )

    $Registered = New-Object 'System.Collections.Generic.HashSet[string]'
    foreach ($suite in $Suites) { [void]$Registered.Add($suite) }
    $Unregistered = New-Object System.Collections.Generic.List[string]
    $HostcoreTestDir = Join-Path $SrcDir "test\com\marrow\hostcore"
    if (Test-Path $HostcoreTestDir) {
        Get-ChildItem -Path $HostcoreTestDir -File -Filter "*Test.java" | Sort-Object Name | ForEach-Object {
            $raw = [IO.File]::ReadAllText($_.FullName, [Text.Encoding]::UTF8)
            if ($raw -match '\bpublic\s+static\s+void\s+main\s*\(') {
                $cls = "com.marrow.hostcore." + $_.BaseName
                if (-not $Registered.Contains($cls)) {
                    $Unregistered.Add($_.Name)
                }
            }
        }
    }
    if ($Unregistered.Count -gt 0) {
        Write-Output ("[build-core] unregistered *Test.java: " + ($Unregistered -join ", "))
    }

    $BloodExe = Find-BloodExe $RepoRoot
    $CrossArgs = @("--repo", $RepoRoot)
    if ($BloodExe) {
        Write-Output "[build-core] Blood: $BloodExe (CrossLangWireTest --require-real)"
        $CrossArgs = @("--require-real", "--repo", $RepoRoot, "--blood", $BloodExe)
    } else {
        Write-Output "[build-core] Blood not found; CrossLangWireTest will skip Blood dump"
    }

    # 6. Run test suites and --self-test on the active JDK.
    $TestCp = "$BridgeJar;$AgentJar;$TestClasses"
    [string[]]$JavaFlags = @()
    if ($JdkMajor -ge 22) {
        $JavaFlags = @("--enable-native-access=ALL-UNNAMED")
    }
    if ($BuildFfm) {
        foreach ($suite in $Suites) {
            if ($suite -eq "com.marrow.hostcore.CrossLangWireTest") {
                & $Java @JavaFlags -ea -cp $TestCp $suite @CrossArgs
            } else {
                & $Java @JavaFlags -ea -cp $TestCp $suite
            }
            if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
        }

        foreach ($suite in @("com.marrow.hostcore.HostCoreRingTest", "com.marrow.hostcore.HostCoreIntegrationTest", "com.marrow.hostcore.HostCoreLifecycleStressTest")) {
            & $Java @JavaFlags -ea "-Dmarrow.backend=jni" -cp $TestCp $suite
            if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
        }

        & $Java @JavaFlags -jar $AgentJar --self-test
        if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
    } else {
        foreach ($suite in $Suites) {
            if ($suite -eq "com.marrow.hostcore.CrossLangWireTest") {
                & $Java @JavaFlags -ea "-Dmarrow.backend=jni" -cp $TestCp $suite @CrossArgs
            } else {
                & $Java @JavaFlags -ea "-Dmarrow.backend=jni" -cp $TestCp $suite
            }
            if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
        }

        & $Java @JavaFlags -jar $AgentJar --self-test
        if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
    }

    # 7. Run all 41 test suites and --self-test on JRE 8 if available (skip when step 6 already ran on JDK 8).
    if ($JdkMajor -ne 8) {
        $Java8 = Find-Java8Exe
        if ($Java8) {
            Write-Output "[build-core] JRE 8: $Java8"
            foreach ($suite in $Suites) {
                if ($suite -eq "com.marrow.hostcore.CrossLangWireTest") {
                    & $Java8 -ea -cp $TestCp $suite @CrossArgs
                } else {
                    & $Java8 -ea -cp $TestCp $suite
                }
                if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
            }
            & $Java8 -jar $AgentJar --self-test
            if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
        } elseif ($env:MARROW_REQUIRE_JAVA8 -eq "1") {
            throw "JRE 8 required (MARROW_REQUIRE_JAVA8=1) but not found. Set MARROW_JAVA8_HOME."
        } else {
            Write-Output "[build-core] JRE 8 not found; skipping Java 8 runtime tests (set MARROW_JAVA8_HOME to enable)."
        }
    }

    $agentBytes = (Get-Item $AgentJar).Length
    $bridgeBytes = (Get-Item $BridgeJar).Length
    Write-Output "[build-core] OK: $BridgeJar ($bridgeBytes B), $AgentJar ($agentBytes B)"
} finally {
    Pop-Location
}
