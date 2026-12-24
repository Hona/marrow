$ErrorActionPreference = "Stop"
$ProbeDir = $PSScriptRoot
$HostDir = Split-Path -Parent $ProbeDir
$BuildDir = Join-Path $HostDir "build"

$PrismRoot = if ($env:MARROW_PRISM_DIR) { $env:MARROW_PRISM_DIR } elseif ($env:APPDATA) { Join-Path $env:APPDATA "PrismLauncher" } else { "" }
$JdkBin = if ($PrismRoot) { Join-Path $PrismRoot "java\java-runtime-epsilon\bin" } else { "" }
if (-not $JdkBin -or -not (Test-Path (Join-Path $JdkBin "javac.exe"))) {
    if ($env:JAVA_HOME) { $JdkBin = Join-Path $env:JAVA_HOME "bin" } else { $JdkBin = "" }
}
$Javac = if ($JdkBin) { Join-Path $JdkBin "javac.exe" } else { "javac" }
$Java = if ($JdkBin) { Join-Path $JdkBin "java.exe" } else { "java" }
$Jar = if ($JdkBin) { Join-Path $JdkBin "jar.exe" } else { "jar" }

# "java -version" prints to stderr. Under "Stop", Windows PowerShell 5.1 turns
# redirected native stderr into a terminating error, so read the banner under "Continue".
function Get-JavaVersionLine([string]$Exe) {
    $ErrorActionPreference = "Continue"
    return (& $Exe -version 2>&1 | ForEach-Object { "$_" } | Select-Object -First 1)
}

function Get-JavaMajor([string]$VerLine) {
    if ($VerLine -match '"1\.(\d+)') { return [int]$Matches[1] }
    if ($VerLine -match '"(\d+)') { return [int]$Matches[1] }
    if ($VerLine -match '\b(\d+)\.') { return [int]$Matches[1] }
    return 0
}

$JdkMajor = Get-JavaMajor (Get-JavaVersionLine $Java)

$ProbeClasses = Join-Path $BuildDir "classes-probe"
$OffscreenClasses = Join-Path $BuildDir "classes-offscreen"
$TestClasses = Join-Path $BuildDir "classes-probe-test"
$SmokeDir = Join-Path $BuildDir "probe-smoke"
$ProbeJar = Join-Path $BuildDir "bench-probe.jar"
$OffscreenJar = Join-Path $BuildDir "offscreen-surface.jar"
$Manifest = Join-Path $BuildDir "PROBE-MANIFEST.MF"
$OffscreenManifest = Join-Path $BuildDir "OFFSCREEN-MANIFEST.MF"

foreach ($d in @($ProbeClasses, $OffscreenClasses, $TestClasses, $SmokeDir)) {
    if (Test-Path $d) { Remove-Item -Recurse -Force $d }
}
foreach ($f in @($ProbeJar, $OffscreenJar)) {
    if (Test-Path $f) { Remove-Item -Force $f }
}
New-Item -ItemType Directory -Force -Path $ProbeClasses, $OffscreenClasses, $TestClasses, $SmokeDir | Out-Null

# 1. Informational LOC summary (matching build.sh) and zero em-dash check
$AgentSrc = Join-Path $ProbeDir "BenchProbeAgent.java"
$OffscreenSrc = Join-Path $ProbeDir "OffscreenSurfaceAgent.java"
$Loc = (Get-Content $AgentSrc).Count
$OffLoc = (Get-Content $OffscreenSrc).Count
Write-Output ("  {0,4}  BenchProbeAgent.java (informational)" -f $Loc)
Write-Output ("  {0,4}  OffscreenSurfaceAgent.java (informational)" -f $OffLoc)
foreach ($src in @($AgentSrc, $OffscreenSrc, (Join-Path $ProbeDir "BenchProbeSelfTest.java"), $MyInvocation.MyCommand.Path)) {
    $raw = Get-Content -Raw -Encoding Utf8 $src
    if ($raw.Contains([char]0x2014)) { Write-Error "Em dash (U+2014) found in $src"; exit 1 }
}

# 2. Compile BenchProbeAgent.java (--release 8, runs on Java 8, 21, and 25 with zero preview flags)
& $Javac --release 8 -Xlint:all,-options -Werror -d $ProbeClasses $AgentSrc
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

@(
    "Manifest-Version: 1.0"
    "Premain-Class: com.marrow.probe.BenchProbeAgent"
    "Agent-Class: com.marrow.probe.BenchProbeAgent"
    "Can-Retransform-Classes: true"
    ""
) | Set-Content -Encoding Ascii $Manifest
& $Jar --create --file $ProbeJar --manifest $Manifest -C $ProbeClasses .
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

# 2b. Compile OffscreenSurfaceAgent.java (--release 25, zero Minecraft JAR dependency) when JDK >= 25
if ($JdkMajor -ge 25) {
    & $Javac --release 25 -Xlint:all -Werror -d $OffscreenClasses $OffscreenSrc
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
    @(
        "Manifest-Version: 1.0"
        "Premain-Class: com.marrow.probe.OffscreenSurfaceAgent"
        "Agent-Class: com.marrow.probe.OffscreenSurfaceAgent"
        "Can-Retransform-Classes: true"
        ""
    ) | Set-Content -Encoding Ascii $OffscreenManifest
    & $Jar --create --file $OffscreenJar --manifest $OffscreenManifest -C $OffscreenClasses .
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
} else {
    Write-Output "[build] skipping offscreen-surface.jar (requires JDK >= 25, found $JdkMajor)"
}

# 3. Compile and run BenchProbeSelfTest (Java 25 ClassFile.verify + zero-alloc + JSON + real JARs)
if ($JdkMajor -ge 25) {
    $TestSrc = Join-Path $ProbeDir "BenchProbeSelfTest.java"
    & $Javac --release 25 -Xlint:all -Werror -cp "$ProbeJar;$OffscreenJar" -d $TestClasses $TestSrc
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
    & $Java -ea --enable-native-access=ALL-UNNAMED -cp "$ProbeJar;$OffscreenJar;$TestClasses" com.marrow.probe.BenchProbeSelfTest $BuildDir
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
} else {
    Write-Output "[build] skipping BenchProbeSelfTest (requires JDK >= 25, found $JdkMajor)"
}

# 4. Live -javaagent smoke test (Java 8 bytecode target) run on Java 25 and Java 21 (if installed)
$SmokeSrc = Join-Path $SmokeDir "src"
$SmokeCls = Join-Path $SmokeDir "cls"
New-Item -ItemType Directory -Force -Path (Join-Path $SmokeSrc "org\lwjgl\glfw"), $SmokeCls | Out-Null
@'
package org.lwjgl.glfw;
public final class GLFW {
    public static int swaps;
    public static void glfwSwapBuffers(long window) { swaps++; }
    public static void glfwGetFramebufferSize(long window, int[] w, int[] h) { w[0] = 1920; h[0] = 1080; }
}
'@ | Set-Content -Encoding Ascii (Join-Path $SmokeSrc "org\lwjgl\glfw\GLFW.java")
@'
public final class ProbeSmoke {
    public static void main(String[] args) throws Exception {
        Class<?> hook = Class.forName("com.marrow.probe.BenchProbeAgent$Hook");
        if (hook.getClassLoader() != null) throw new AssertionError("Hook not on bootstrap classloader");
        for (int i = 0; i < 50; i++) org.lwjgl.glfw.GLFW.glfwSwapBuffers(42L);
        throw new AssertionError("Expected bench-probe.jar to exit via System.exit(0)");
    }
}
'@ | Set-Content -Encoding Ascii (Join-Path $SmokeSrc "ProbeSmoke.java")
& $Javac --release 8 -Xlint:all,-options -Werror -d $SmokeCls (Join-Path $SmokeSrc "org\lwjgl\glfw\GLFW.java") (Join-Path $SmokeSrc "ProbeSmoke.java")
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

$Runtimes = @($Java)
$Java21 = if ($PrismRoot) { Join-Path $PrismRoot "java\java-runtime-delta\bin\java.exe" } else { "" }
if ($Java21 -and (Test-Path $Java21) -and ($Java21 -ne $Java)) { $Runtimes += $Java21 }
foreach ($rt in $Runtimes) {
    $ver = Get-JavaVersionLine $rt
    $rtMajor = Get-JavaMajor $ver
    $extra = @()
    if ($rtMajor -ge 22) { $extra += "--enable-native-access=ALL-UNNAMED" }
    $trialOut = Join-Path $SmokeDir ("trial-" + [IO.Path]::GetRandomFileName() + ".json")
    $stdout = (& $rt @extra "-javaagent:$ProbeJar" "-Dbench.probe.warmup=3" "-Dbench.probe.frames=5" "-Dbench.probe.width=640" "-Dbench.probe.height=480" "-Dbench.probe.out=$trialOut" "-Dbench.probe.quit=true" -cp $SmokeCls ProbeSmoke) -join "`n"
    if ($LASTEXITCODE -ne 0) { Write-Error "Smoke failed on $rt (exit $LASTEXITCODE): $stdout"; exit $LASTEXITCODE }
    if ($stdout -notmatch '\[BenchProbe\] splash_done') { Write-Error "Missing splash_done marker on $rt"; exit 1 }
    $json = Get-Content -Raw -Encoding Utf8 $trialOut | ConvertFrom-Json
    if ($json.gl_width -ne 1920 -or $json.gl_height -ne 1080 -or $json.frame_ns.Count -ne 5 -or $json.present_hook_kind -ne 1) {
        Write-Error "Unexpected smoke JSON on $rt : $(Get-Content -Raw $trialOut)"
        exit 1
    }
    if ($rtMajor -ge 22 -and ($null -eq $json.rss_mb_peak -or $json.rss_mb_peak -le 0)) {
        Write-Error "Expected positive rss_mb_peak on $rt : $(Get-Content -Raw $trialOut)"
        exit 1
    }
    Write-Output "[build] smoke OK ($ver): res=$($json.gl_width)x$($json.gl_height) frames=$($json.frame_ns.Count) rss_peak=$($json.rss_mb_peak)MB"
}

# 5. Live named JPMS module smoke test (matches NeoForge ModuleClassLoader on Java 21/25)
$ModSrc = Join-Path $SmokeDir "modsrc"
$ModOut = Join-Path $SmokeDir "mods"
New-Item -ItemType Directory -Force -Path (Join-Path $ModSrc "org.lwjgl.glfw\org\lwjgl\glfw"), $ModOut | Out-Null
"module org.lwjgl.glfw { exports org.lwjgl.glfw; }" | Set-Content -Encoding Ascii (Join-Path $ModSrc "org.lwjgl.glfw\module-info.java")
@'
package org.lwjgl.glfw;
public final class GLFW {
    public static void glfwSwapBuffers(long window) {}
    public static void glfwGetFramebufferSize(long window, int[] w, int[] h) { w[0] = 2560; h[0] = 1440; }
    public static void main(String[] args) { for (int i = 0; i < 20; i++) glfwSwapBuffers(7L); throw new AssertionError("expected exit"); }
}
'@ | Set-Content -Encoding Ascii (Join-Path $ModSrc "org.lwjgl.glfw\org\lwjgl\glfw\GLFW.java")
& $Javac --release 21 -d (Join-Path $ModOut "org.lwjgl.glfw") (Join-Path $ModSrc "org.lwjgl.glfw\module-info.java") (Join-Path $ModSrc "org.lwjgl.glfw\org\lwjgl\glfw\GLFW.java")
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
foreach ($rt in $Runtimes) {
    $ver = Get-JavaVersionLine $rt
    $rtMajor = Get-JavaMajor $ver
    $extra = @()
    if ($rtMajor -ge 22) { $extra += "--enable-native-access=ALL-UNNAMED" }
    $modTrial = Join-Path $SmokeDir ("trial-jpms-" + [IO.Path]::GetRandomFileName() + ".json")
    & $rt @extra "-javaagent:$ProbeJar" "-Dbench.probe.warmup=1" "-Dbench.probe.frames=3" "-Dbench.probe.out=$modTrial" "-Dbench.probe.quit=true" --module-path $ModOut -m org.lwjgl.glfw/org.lwjgl.glfw.GLFW
    if ($LASTEXITCODE -ne 0) { Write-Error "JPMS smoke failed on $rt (exit $LASTEXITCODE)"; exit $LASTEXITCODE }
    $mj = Get-Content -Raw -Encoding Utf8 $modTrial | ConvertFrom-Json
    if ($mj.gl_width -ne 2560 -or $mj.gl_height -ne 1440 -or $mj.frame_ns.Count -ne 3) { Write-Error "Unexpected JPMS JSON on $rt"; exit 1 }
    Write-Output "[build] JPMS named-module smoke OK ($ver): res=$($mj.gl_width)x$($mj.gl_height) frames=$($mj.frame_ns.Count)"
}

Write-Output "[build] OK: $ProbeJar ($((Get-Item $ProbeJar).Length) B)"
if (Test-Path $OffscreenJar) {
    Write-Output "[build] OK: $OffscreenJar ($((Get-Item $OffscreenJar).Length) B)"
}
