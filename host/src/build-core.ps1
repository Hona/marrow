$ErrorActionPreference = "Stop"

$SrcDir = $PSScriptRoot
$HostDir = Split-Path -Parent $SrcDir
$RepoRoot = Split-Path -Parent $HostDir
$BuildDir = Join-Path $HostDir "build"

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
    if ($raw -match '^([0-9]+)') {
        $major = [int]$Matches[1]
    }
    if ($major -lt 25) { return $null }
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
        if ($info) { return $info }
    }
    $pathJavac = Get-Command javac -ErrorAction SilentlyContinue
    if ($pathJavac) {
        $bin = Split-Path -Parent $pathJavac.Source
        $info = Get-JdkInfo $bin
        if ($info) { return $info }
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

# javac reads its arguments from a file: Windows allows 32,767 characters on a command line, which the sources of the
# Minecraft adapter and its classpath pass. The file is UTF-8 without a BOM, and it is named relative to the repository
# root, as the javac launcher opens it only by a name in the system code page.
function Invoke-Javac([string]$Name, [string[]]$Arguments) {
    $rel = "host/build/javac-$Name.args"
    $lines = [string[]]@($Arguments | ForEach-Object { '"' + $_.Replace('\', '/') + '"' })
    [IO.File]::WriteAllLines((Join-Path $RepoRoot $rel), $lines, (New-Object Text.UTF8Encoding $false))
    & $Javac "@$rel"
}

Push-Location -LiteralPath $RepoRoot
try {
    $JdkInfo = Find-Jdk25Info
    if (-not $JdkInfo) {
        throw "JDK 25+ is required. Set MARROW_JDK25_HOME, MARROW_JDK_HOME, or JAVA_HOME."
    }
    $JdkBin = $JdkInfo.Bin
    $JdkMajor = $JdkInfo.Major
    $Javac = Join-Path $JdkBin "javac.exe"
    $Java = Join-Path $JdkBin "java.exe"
    $Jar = Join-Path $JdkBin "jar.exe"
    Write-Output "[build-core] JDK ${JdkMajor}: $JdkBin"

    # Static hygiene gate.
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

    $BridgeClasses = Join-Path $BuildDir "core-classes-bridge"
    $AgentClasses = Join-Path $BuildDir "core-classes-agent"
    $TestClasses = Join-Path $BuildDir "core-classes-test"
    $Mc264TestClasses = Join-Path $BuildDir "core-classes-mc264-test"
    $BridgeJar = Join-Path $BuildDir "marrow-bridge-core.jar"
    $AgentJar = Join-Path $BuildDir "marrow-agent-core.jar"
    $Manifest = Join-Path $BuildDir "core-MANIFEST.MF"

    foreach ($p in @($BridgeClasses, $AgentClasses, $TestClasses, $Mc264TestClasses, $BridgeJar, $AgentJar, $Manifest)) {
        if (Test-Path $p) { Remove-Item -Recurse -Force $p }
    }
    New-Item -ItemType Directory -Force -Path $BridgeClasses, (Join-Path $AgentClasses "META-INF"), $TestClasses | Out-Null
    [string[]]$JavacFlags = @("--release", "25", "-Xlint:all", "-Werror")

    # 1. Compile marrow-bridge-core.jar (JDK 25, java.base only).
    $BridgeSrc = @(Get-ChildItem -Path (Join-Path $SrcDir "bridge") -Recurse -Filter "*.java" | Sort-Object FullName | Select-Object -ExpandProperty FullName)
    Invoke-Javac "bridge" ($JavacFlags + @("-d", $BridgeClasses) + $BridgeSrc)
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
    & $Jar --create --file $BridgeJar -C $BridgeClasses .
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
    & $Jar --validate --file $BridgeJar
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

    # 2. Compile hostcore classes (JDK 25, FFM-only).
    $MainSrc = @(Get-ChildItem -Path (Join-Path $SrcDir "main\java") -Recurse -Filter "*.java" | Sort-Object FullName | Select-Object -ExpandProperty FullName)
    Invoke-Javac "main" ($JavacFlags + @("-cp", $BridgeJar, "-d", $AgentClasses) + $MainSrc)
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

    # 2b. Optionally compile direct-typed Minecraft 26.4.1 adapter when MARROW_MC264_CP is set.
    if ($env:MARROW_MC264_CP) {
        $Mc264Src = @(Get-ChildItem -Path (Join-Path $SrcDir "mc264\java") -Recurse -Filter "*.java" | Sort-Object FullName | Select-Object -ExpandProperty FullName)
        Invoke-Javac "mc264" (@("--release", "25", "-Xlint:all,-classfile", "-Werror", "-cp", "$BridgeJar;$AgentClasses;$($env:MARROW_MC264_CP)", "-d", $AgentClasses) + $Mc264Src)
        if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
        $BsShaderSrc = Join-Path $SrcDir "mc264\shaders\bs"
        $BsShaderDst = Join-Path $AgentClasses "META-INF\marrow\shaders\bs"
        New-Item -ItemType Directory -Force -Path $BsShaderDst | Out-Null
        foreach ($sf in @("bs_common.glsl", "bs_terrain.glsl", "terrain_gbuf.vert", "terrain_gbuf_solid.frag", "terrain_gbuf_cutout.frag", "shadow_terrain.vert", "shadow_terrain_solid.vert", "shadow_cutout.frag")) {
            Copy-Item -LiteralPath (Join-Path $BsShaderSrc $sf) -Destination (Join-Path $BsShaderDst $sf) -Force
        }
        Write-Output "[build-core] compiled com.marrow.mc264 ($($Mc264Src.Count) files)"
    }

    # 3. Package marrow-agent-core.jar and validate it.
    Copy-Item $BridgeJar (Join-Path $AgentClasses "META-INF\marrow-bridge-core.jar")
    $ManifestLines = @(
        "Manifest-Version: 1.0",
        "Premain-Class: com.marrow.hostcore.HostCoreAgent",
        "Agent-Class: com.marrow.hostcore.HostCoreAgent",
        "Main-Class: com.marrow.hostcore.HostCoreAgent",
        "Boot-Class-Path: marrow-bridge-core.jar",
        "Class-Path: marrow-bridge-core.jar",
        "Can-Retransform-Classes: true",
        "Enable-Native-Access: ALL-UNNAMED",
        "",
        ""
    )
    [IO.File]::WriteAllText($Manifest, ($ManifestLines -join "`n"), (New-Object Text.ASCIIEncoding))
    & $Jar --create --file $AgentJar --manifest $Manifest -C $AgentClasses .
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
    & $Jar --validate --file $AgentJar
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

    # 4. Compile all hostcore test suites (JDK 25).
    $TestSrc = @(Get-ChildItem -Path (Join-Path $SrcDir "test") -Recurse -Filter "*.java" | Sort-Object FullName | Select-Object -ExpandProperty FullName)
    Invoke-Javac "test" ($JavacFlags + @("-cp", "$BridgeJar;$AgentJar", "-d", $TestClasses) + $TestSrc)
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

    # Every *Test.java with a main method is a suite.
    $Suites = @(Get-ChildItem -Path (Join-Path $SrcDir "test\com\marrow\hostcore") -File -Filter "*Test.java" | Sort-Object Name | Where-Object {
        [IO.File]::ReadAllText($_.FullName, [Text.Encoding]::UTF8) -match '\bpublic\s+static\s+void\s+main\s*\('
    } | ForEach-Object { "com.marrow.hostcore." + $_.BaseName })
    if ($Suites.Count -eq 0) {
        Write-Output "[build-core] no test suites found"
        exit 1
    }
    Write-Output ("[build-core] " + $Suites.Count + " test suites")

    $BloodExe = Find-BloodExe $RepoRoot
    $CrossArgs = @("--repo", $RepoRoot)
    if ($BloodExe) {
        Write-Output "[build-core] Blood: $BloodExe (CrossLangWireTest --require-real)"
        $CrossArgs = @("--require-real", "--repo", $RepoRoot, "--blood", $BloodExe)
    } else {
        Write-Output "[build-core] Blood not found; CrossLangWireTest will skip Blood dump"
    }

    # 5. Run test suites and --self-test on JDK 25.
    $TestCp = "$BridgeJar;$AgentJar;$TestClasses"
    [string[]]$JavaFlags = @("--enable-native-access=ALL-UNNAMED")
    foreach ($suite in $Suites) {
        if ($suite -eq "com.marrow.hostcore.CrossLangWireTest") {
            & $Java @JavaFlags -ea -cp $TestCp $suite @CrossArgs
        } else {
            & $Java @JavaFlags -ea -cp $TestCp $suite
        }
        if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
    }

    # 5b. Optionally compile and run direct-typed Minecraft 26.4.1 test suites.
    $Mc264TestDir = Join-Path $SrcDir "mc264\test"
    if ($env:MARROW_MC264_CP -and (Test-Path $Mc264TestDir)) {
        $Mc264TestSrc = @(Get-ChildItem -Path $Mc264TestDir -Recurse -Filter "*.java" | Sort-Object FullName | Select-Object -ExpandProperty FullName)
        if ($Mc264TestSrc.Count -gt 0) {
            New-Item -ItemType Directory -Force -Path $Mc264TestClasses | Out-Null
            Invoke-Javac "mc264-test" (@("--release", "25", "-Xlint:all,-classfile", "-Werror", "-cp", "$BridgeJar;$AgentJar;$($env:MARROW_MC264_CP)", "-d", $Mc264TestClasses) + $Mc264TestSrc)
            if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
            $Mc264RunCp = "$BridgeJar;$AgentJar;$Mc264TestClasses;$($env:MARROW_MC264_CP)"
            if ($env:MARROW_MC264_RUNTIME_CP) {
                $Mc264RunCp = "$Mc264RunCp;$($env:MARROW_MC264_RUNTIME_CP)"
            }
            $Mc264Suites = @(Get-ChildItem -Path (Join-Path $Mc264TestDir "com\marrow\mc264") -File -Filter "*Test.java" | Sort-Object Name | Where-Object {
                [IO.File]::ReadAllText($_.FullName, [Text.Encoding]::UTF8) -match '\bpublic\s+static\s+void\s+main\s*\('
            } | ForEach-Object { "com.marrow.mc264." + $_.BaseName })
            foreach ($suite in $Mc264Suites) {
                & $Java @JavaFlags -ea -cp $Mc264RunCp $suite
                if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
            }
        }
    }

    & $Java @JavaFlags -jar $AgentJar --self-test
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

    $agentBytes = (Get-Item $AgentJar).Length
    $bridgeBytes = (Get-Item $BridgeJar).Length
    Write-Output "[build-core] OK: $BridgeJar ($bridgeBytes B), $AgentJar ($agentBytes B)"
} finally {
    Pop-Location
}
