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

$ProbeClasses = Join-Path $BuildDir "classes-probe"
$TestClasses = Join-Path $BuildDir "classes-probe-test"
$SmokeDir = Join-Path $BuildDir "probe-smoke"
$ProbeJar = Join-Path $BuildDir "bench-probe.jar"
$Manifest = Join-Path $BuildDir "PROBE-MANIFEST.MF"

foreach ($d in @($ProbeClasses, $TestClasses, $SmokeDir)) {
    if (Test-Path $d) { Remove-Item -Recurse -Force $d }
}
if (Test-Path $ProbeJar) { Remove-Item -Force $ProbeJar }
New-Item -ItemType Directory -Force -Path $ProbeClasses, $TestClasses, $SmokeDir | Out-Null

# 1. Informational LOC summary (matching build.sh) and zero em-dash check
$AgentSrc = Join-Path $ProbeDir "BenchProbeAgent.java"
$Loc = (Get-Content $AgentSrc).Count
Write-Output ("  {0,4}  BenchProbeAgent.java (informational)" -f $Loc)
foreach ($src in @($AgentSrc, (Join-Path $ProbeDir "BenchProbeSelfTest.java"), $MyInvocation.MyCommand.Path)) {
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

# 3. Compile and run BenchProbeSelfTest (Java 25 ClassFile.verify + zero-alloc + JSON + real JARs)
$TestSrc = Join-Path $ProbeDir "BenchProbeSelfTest.java"
& $Javac --release 25 -Xlint:all -Werror -cp $ProbeJar -d $TestClasses $TestSrc
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
& $Java -ea -cp "$ProbeJar;$TestClasses" com.marrow.probe.BenchProbeSelfTest $BuildDir
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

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

# "java -version" prints to stderr. Under "Stop", Windows PowerShell 5.1 turns
# redirected native stderr into a terminating error, so read the banner under "Continue".
function Get-JavaVersionLine([string]$Exe) {
    $ErrorActionPreference = "Continue"
    return (& $Exe -version 2>&1 | ForEach-Object { "$_" } | Select-Object -First 1)
}

$Runtimes = @($Java)
$Java21 = if ($PrismRoot) { Join-Path $PrismRoot "java\java-runtime-delta\bin\java.exe" } else { "" }
if ($Java21 -and (Test-Path $Java21) -and ($Java21 -ne $Java)) { $Runtimes += $Java21 }
foreach ($rt in $Runtimes) {
    $ver = Get-JavaVersionLine $rt
    $trialOut = Join-Path $SmokeDir ("trial-" + [IO.Path]::GetRandomFileName() + ".json")
    $stdout = (& $rt "-javaagent:$ProbeJar" "-Dbench.probe.warmup=3" "-Dbench.probe.frames=5" "-Dbench.probe.width=640" "-Dbench.probe.height=480" "-Dbench.probe.out=$trialOut" "-Dbench.probe.quit=true" -cp $SmokeCls ProbeSmoke) -join "`n"
    if ($LASTEXITCODE -ne 0) { Write-Error "Smoke failed on $rt (exit $LASTEXITCODE): $stdout"; exit $LASTEXITCODE }
    if ($stdout -notmatch '\[BenchProbe\] splash_done') { Write-Error "Missing splash_done marker on $rt"; exit 1 }
    $json = Get-Content -Raw -Encoding Utf8 $trialOut | ConvertFrom-Json
    if ($json.gl_width -ne 1920 -or $json.gl_height -ne 1080 -or $json.frame_ns.Count -ne 5) {
        Write-Error "Unexpected smoke JSON on $rt : $(Get-Content -Raw $trialOut)"
        exit 1
    }
    Write-Output "[build] smoke OK ($ver): res=$($json.gl_width)x$($json.gl_height) frames=$($json.frame_ns.Count)"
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
    $modTrial = Join-Path $SmokeDir ("trial-jpms-" + [IO.Path]::GetRandomFileName() + ".json")
    & $rt "-javaagent:$ProbeJar" "-Dbench.probe.warmup=1" "-Dbench.probe.frames=3" "-Dbench.probe.out=$modTrial" "-Dbench.probe.quit=true" --module-path $ModOut -m org.lwjgl.glfw/org.lwjgl.glfw.GLFW
    if ($LASTEXITCODE -ne 0) { Write-Error "JPMS smoke failed on $rt (exit $LASTEXITCODE)"; exit $LASTEXITCODE }
    $mj = Get-Content -Raw -Encoding Utf8 $modTrial | ConvertFrom-Json
    if ($mj.gl_width -ne 2560 -or $mj.gl_height -ne 1440 -or $mj.frame_ns.Count -ne 3) { Write-Error "Unexpected JPMS JSON on $rt"; exit 1 }
    Write-Output "[build] JPMS named-module smoke OK ($ver): res=$($mj.gl_width)x$($mj.gl_height) frames=$($mj.frame_ns.Count)"
}

Write-Output "[build] OK: $ProbeJar ($((Get-Item $ProbeJar).Length) B)"
