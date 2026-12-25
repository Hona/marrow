param(
    [string]$VulkanBin = "",
    [string]$OutSpvDir = "",
    [switch]$SkipMsl
)

$ErrorActionPreference = "Stop"

$SrcDir = $PSScriptRoot
$ShaderDir = Join-Path $SrcDir "mc264\shaders\bs"
$JavaOut = Join-Path $SrcDir "mc264\java\com\marrow\mc264\bloodstream\BloodstreamSpirv.java"

if (-not $OutSpvDir) {
    $tmpRoot = if ($env:TEMP) { $env:TEMP } else { [IO.Path]::GetTempPath() }
    $OutSpvDir = Join-Path $tmpRoot "opencode\bs-v2\spv"
}
New-Item -ItemType Directory -Force -Path $OutSpvDir | Out-Null
New-Item -ItemType Directory -Force -Path (Split-Path -Parent $JavaOut) | Out-Null

function Find-VulkanTool([string]$Name) {
    $candidates = New-Object System.Collections.Generic.List[string]
    if ($VulkanBin) { $candidates.Add((Join-Path $VulkanBin "$Name.exe")) }
    if ($env:VULKAN_SDK) { $candidates.Add((Join-Path $env:VULKAN_SDK "Bin\$Name.exe")) }
    if (Test-Path "C:\VulkanSDK") {
        Get-ChildItem -Path "C:\VulkanSDK" -Directory -ErrorAction SilentlyContinue |
            Sort-Object Name -Descending |
            ForEach-Object { $candidates.Add((Join-Path $_.FullName "Bin\$Name.exe")) }
    }
    foreach ($c in $candidates) {
        if (Test-Path -LiteralPath $c -PathType Leaf) { return $c }
    }
    $cmd = Get-Command $Name -ErrorAction SilentlyContinue
    if ($cmd -and $cmd.Source) { return $cmd.Source }
    throw "Required Vulkan SDK tool not found: $Name. Set VULKAN_SDK or pass -VulkanBin."
}

$Glslc = Find-VulkanTool "glslc"
$SpirvVal = Find-VulkanTool "spirv-val"
$SpirvCross = Find-VulkanTool "spirv-cross"

# Exact 40 entrypoints (38 core Bloodstream v2 + 2 persistent LOD G-buffer shaders).
$Shaders = @(
    @{ Method = "fullscreenVert";         File = "fullscreen.vert";          Pc = 0;  Expect = @() },
    @{ Method = "shadowTerrainSolidVert"; File = "shadow_terrain_solid.vert"; Pc = 16; Expect = @(0, 1) },
    @{ Method = "shadowTerrainVert";      File = "shadow_terrain.vert";      Pc = 16; Expect = @(0, 1, 2) },
    @{ Method = "shadowSolidFrag";        File = "shadow_solid.frag";        Pc = 0;  Expect = @() },
    @{ Method = "shadowCutoutFrag";       File = "shadow_cutout.frag";       Pc = 0;  Expect = @(3) },
    @{ Method = "shadowColorFrag";        File = "shadow_color.frag";        Pc = 0;  Expect = @(3) },
    @{ Method = "terrainGbufVert";        File = "terrain_gbuf.vert";        Pc = 0;  Expect = @(0, 1, 2) },
    @{ Method = "terrainGbufSolidFrag";   File = "terrain_gbuf_solid.frag";  Pc = 0;  Expect = @(0, 3) },
    @{ Method = "terrainGbufCutoutFrag";  File = "terrain_gbuf_cutout.frag"; Pc = 0;  Expect = @(0, 3) },
    @{ Method = "lodGbufVert";            File = "lod_gbuf.vert";            Pc = 0;  Expect = @(0) },
    @{ Method = "lodGbufFrag";            File = "lod_gbuf.frag";            Pc = 0;  Expect = @(1, 2) },
    @{ Method = "entityGbufVert";         File = "entity_gbuf.vert";         Pc = 0;  Expect = @(0, 1, 4) },
    @{ Method = "entityGbufOpaqueFrag";   File = "entity_gbuf_opaque.frag";  Pc = 0;  Expect = @(1, 2, 3) },
    @{ Method = "entityGbufCutoutFrag";   File = "entity_gbuf_cutout.frag";  Pc = 0;  Expect = @(1, 2, 3) },
    @{ Method = "entityGbufSimpleFrag";   File = "entity_gbuf_simple.frag";  Pc = 0;  Expect = @(1, 2) },
    @{ Method = "entityGbufEmissiveFrag"; File = "entity_gbuf_emissive.frag"; Pc = 0; Expect = @(1, 2) },
    @{ Method = "entityShadowVert";       File = "entity_shadow.vert";       Pc = 0;  Expect = @(0, 1) },
    @{ Method = "entityShadowCutoutFrag"; File = "entity_shadow_cutout.frag"; Pc = 0; Expect = @(2) },
    @{ Method = "blockGbufVert";          File = "block_gbuf.vert";          Pc = 0;  Expect = @(0, 1, 4) },
    @{ Method = "blockGbufFrag";          File = "block_gbuf.frag";          Pc = 0;  Expect = @(1, 2) },
    @{ Method = "posColorGbufVert";       File = "pos_color_gbuf.vert";      Pc = 0;  Expect = @(0, 1) },
    @{ Method = "posColorGbufFrag";       File = "pos_color_gbuf.frag";      Pc = 0;  Expect = @(1) },
    @{ Method = "discardVert";            File = "discard.vert";             Pc = 0;  Expect = @() },
    @{ Method = "discardGbufFrag";        File = "discard_gbuf.frag";        Pc = 0;  Expect = @() },
    @{ Method = "discardShadowFrag";      File = "discard_shadow.frag";      Pc = 0;  Expect = @() },
    @{ Method = "discardColorFrag";       File = "discard_color.frag";       Pc = 0;  Expect = @() },
    @{ Method = "skyLutFrag";             File = "sky_lut.frag";             Pc = 0;  Expect = @(0, 1) },
    @{ Method = "giFrag";                 File = "gi.frag";                  Pc = 0;  Expect = @(0, 1, 2, 3, 4, 5, 6, 7, 8) },
    @{ Method = "volumetricsFrag";        File = "volumetrics.frag";         Pc = 0;  Expect = @(0, 1, 2, 3, 4, 5, 6, 7, 8) },
    @{ Method = "deferredFrag";           File = "deferred.frag";            Pc = 0;  Expect = @(0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15) },
    @{ Method = "waterVert";              File = "water.vert";               Pc = 16; Expect = @(0, 2, 3) },
    @{ Method = "waterFrag";              File = "water.frag";               Pc = 0;  Expect = @(0, 1, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14) },
    @{ Method = "waterDepthFrag";         File = "water_depth.frag";         Pc = 0;  Expect = @(13) },
    @{ Method = "taaFrag";                File = "taa.frag";                 Pc = 0;  Expect = @(0, 1, 2, 3, 4, 5) },
    @{ Method = "bloomDownFrag";          File = "bloom_down.frag";          Pc = 32; Expect = @(0) },
    @{ Method = "bloomUpFrag";            File = "bloom_up.frag";            Pc = 16; Expect = @(0) },
    @{ Method = "exposureFrag";           File = "exposure.frag";            Pc = 0;  Expect = @(0, 1, 2) },
    @{ Method = "stylePostFrag";          File = "style_post.frag";          Pc = 0;  Expect = @(0, 1, 2, 3, 4) },
    @{ Method = "finalFrag";              File = "final.frag";               Pc = 0;  Expect = @(0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12) },
    @{ Method = "depthClearFrag";         File = "depth_clear.frag";         Pc = 0;  Expect = @() }
)

if ($Shaders.Count -ne 40) {
    throw "Expected 40 shaders, got $($Shaders.Count)"
}

$ExpectedBsFrameOffsets = @{
    "shadowViewProj"      = 512
    "shadowAtlasRect"     = 768
    "shadowSplits"        = 832
    "shadowInfo"          = 848
    "camBlockPos"         = 864
    "ctrl"                = 1168
    "pp"                  = 1200
    "sp"                  = 1312
    "colorShadowViewProj" = 1568
    "quality0"            = 1632
    "quality1"            = 1648
    "cardinal"            = 1664
    "biomeWaterCol"       = 1680
    "prevJitter"          = 1696
    "_reserved"           = 1712
}

$TotalBytes = 0
$Compiled = New-Object System.Collections.Generic.List[object]
$ReflByMethod = @{}
$BsFrameChecked = $false
$BsLightsChecked = $false
$Failures = New-Object System.Collections.Generic.List[string]

foreach ($s in $Shaders) {
    $srcPath = Join-Path $ShaderDir $s.File
    $spvPath = Join-Path $OutSpvDir "$($s.Method).spv"
    $mslPath = Join-Path $OutSpvDir "$($s.Method).metal"
    $jsonPath = Join-Path $OutSpvDir "$($s.Method).json"

    if (-not (Test-Path -LiteralPath $srcPath -PathType Leaf)) {
        throw "Missing shader source: $srcPath"
    }

    # 1. Compile GLSL 450 -> Vulkan 1.0 SPIR-V with -O -Werror.
    $ErrorActionPreference = "Continue"
    $out = & $Glslc --target-env=vulkan1.0 -O -Werror -I $ShaderDir $srcPath -o $spvPath 2>&1 | Out-String
    $rc = $LASTEXITCODE
    $ErrorActionPreference = "Stop"
    if ($rc -ne 0) {
        $Failures.Add("glslc FAILED [$($s.File)]:`n$out")
        continue
    }

    # 2. Validate SPIR-V for Vulkan 1.0.
    $ErrorActionPreference = "Continue"
    $vout = & $SpirvVal --target-env vulkan1.0 $spvPath 2>&1 | Out-String
    $vrc = $LASTEXITCODE
    $ErrorActionPreference = "Stop"
    if ($vrc -ne 0) {
        $Failures.Add("spirv-val FAILED [$($s.File)]:`n$vout")
        continue
    }

    # 3. Verify MSL 3.0 translation (matches SpvcMslTranslator options).
    if (-not $SkipMsl) {
        $mslArgs = @("--msl", "--msl-version", "30000", "--msl-decoration-binding", "--msl-texture-buffer-native")
        if ($s.File.EndsWith(".vert")) {
            $mslArgs += "--flip-vert-y"
        }
        $ErrorActionPreference = "Continue"
        $mout = & $SpirvCross $spvPath @mslArgs --output $mslPath 2>&1 | Out-String
        $mrc = $LASTEXITCODE
        $ErrorActionPreference = "Stop"
        if ($mrc -ne 0) {
            $Failures.Add("spirv-cross MSL FAILED [$($s.File)]:`n$mout")
            continue
        }
    }

    # 4. Reflect bindings, UBO sizes/offsets, push constants, and stage I/O.
    $ErrorActionPreference = "Continue"
    $rout = & $SpirvCross $spvPath --reflect --output $jsonPath 2>&1 | Out-String
    $rrc = $LASTEXITCODE
    $ErrorActionPreference = "Stop"
    if ($rrc -ne 0) {
        $Failures.Add("spirv-cross reflect FAILED [$($s.File)]:`n$rout")
        continue
    }

    $refl = [IO.File]::ReadAllText($jsonPath, [Text.Encoding]::UTF8) | ConvertFrom-Json
    $ReflByMethod[$s.Method] = $refl

    $activeBindings = New-Object System.Collections.Generic.List[int]
    $bindingDesc = New-Object System.Collections.Generic.List[string]
    foreach ($cat in @("ubos", "textures", "ssbos", "images", "separate_images", "separate_samplers", "subpass_inputs")) {
        $items = $refl.PSObject.Properties[$cat]
        if (-not $items -or -not $items.Value) { continue }
        foreach ($item in $items.Value) {
            $setIdx = [int]$item.set
            $bindIdx = [int]$item.binding
            if ($setIdx -ne 0) {
                $Failures.Add("[$($s.File)] descriptor '$($item.name)' uses set=$setIdx (must be 0)")
            }
            if ($bindIdx -lt 0 -or $bindIdx -gt 15) {
                $Failures.Add("[$($s.File)] descriptor '$($item.name)' uses binding=$bindIdx (must be 0..15)")
            }
            $activeBindings.Add($bindIdx)
            $kind = if ($cat -eq "ubos") { "ubo:$($item.block_size)B" } else { "$($item.type)" }
            $bindingDesc.Add("b$bindIdx($($item.name):$kind)")

            # glslc -O strips OpName debug strings, so verify UBO block_size by binding & shader role.
            if ($cat -eq "ubos") {
                $isVanillaRedirect = $s.File -match '^(entity_|block_gbuf|pos_color_gbuf)'
                $bsz = [int]$item.block_size
                if ((-not $isVanillaRedirect -and $bindIdx -eq 0) -or ($isVanillaRedirect -and $bindIdx -eq 4)) {
                    if ($bsz -ne 1792) {
                        $Failures.Add("[$($s.File)] BsFrame (b$bindIdx) block_size=$bsz, expected 1792")
                    }
                    $BsFrameChecked = $true
                } elseif ((-not $isVanillaRedirect) -and $bindIdx -eq 1 -and ($s.Method -eq "deferredFrag" -or $s.Method -eq "waterFrag")) {
                    if ($bsz -ne 1024) {
                        $Failures.Add("[$($s.File)] BsLights (b1) block_size=$bsz, expected 1024")
                    }
                    $BsLightsChecked = $true
                } elseif ((-not $isVanillaRedirect) -and $bindIdx -eq 1 -and $s.Method -eq "lodGbufFrag") {
                    if ($bsz -ne 160) {
                        $Failures.Add("[$($s.File)] MarrowLodFrame (b1) block_size=$bsz, expected 160")
                    }
                } elseif ($isVanillaRedirect -and $bindIdx -eq 0 -and $bsz -ne 64) {
                    $Failures.Add("[$($s.File)] Projection (b0) block_size=$bsz, expected 64")
                } elseif ($isVanillaRedirect -and $bindIdx -eq 1 -and $bsz -ne 156) {
                    $Failures.Add("[$($s.File)] DynamicTransforms (b1) block_size=$bsz, expected 156")
                }
            }
        }
    }

    # Check push constants.
    $pcSize = 0
    if ($refl.PSObject.Properties["push_constants"] -and $refl.push_constants) {
        if ($refl.push_constants.Count -gt 1) {
            $Failures.Add("[$($s.File)] more than 1 push_constant block")
        }
        $pcType = $refl.types.PSObject.Properties[$refl.push_constants[0].type].Value
        $maxEnd = 0
        foreach ($m in $pcType.members) {
            $sz = switch ($m.type) {
                "float" { 4 }
                "uint"  { 4 }
                "int"   { 4 }
                "vec2"  { 8 }
                "vec3"  { 12 }
                "vec4"  { 16 }
                "mat4"  { 64 }
                default { 16 }
            }
            $end = [int]$m.offset + $sz
            if ($end -gt $maxEnd) { $maxEnd = $end }
        }
        $pcSize = $maxEnd
    }
    if ($pcSize -gt $s.Pc) {
        $Failures.Add("[$($s.File)] push constant size $pcSize exceeds expected $($s.Pc)")
    }
    if ($s.Pc -gt 0 -and $pcSize -ne $s.Pc) {
        $Failures.Add("[$($s.File)] push constant size $pcSize != expected $($s.Pc)")
    }

    # Check expected bindings (detect any pruned or unexpected binding).
    $sortedActive = @($activeBindings | Sort-Object -Unique)
    $sortedExpect = @($s.Expect | Sort-Object -Unique)
    $missing = @($sortedExpect | Where-Object { $sortedActive -notcontains $_ })
    $extra = @($sortedActive | Where-Object { $sortedExpect -notcontains $_ })
    $note = ""
    if ($missing.Count -gt 0) {
        $note += " PRUNED:[$(($missing -join ','))]"
        $Failures.Add("[$($s.File)] missing/pruned bindings: $($missing -join ',')")
    }
    if ($extra.Count -gt 0) {
        $note += " EXTRA:[$(($extra -join ','))]"
        $Failures.Add("[$($s.File)] unexpected extra bindings: $($extra -join ',')")
    }

    $bytes = [IO.File]::ReadAllBytes($spvPath)
    if ($bytes.Length -lt 20 -or ($bytes.Length % 4) -ne 0) {
        $Failures.Add("[$($s.File)] invalid SPIR-V length $($bytes.Length)")
    }
    $TotalBytes += $bytes.Length
    $sortedDesc = ($bindingDesc | Sort-Object { [int](($_ -replace '^b(\d+).*', '$1')) }) -join ", "
    if (-not $sortedDesc) { $sortedDesc = "(none)" }
    Write-Output ("  OK  {0,-24} {1,6} B  pc={2,2}B  {3}{4}" -f $s.Method, $bytes.Length, $pcSize, $sortedDesc, $note)

    $Compiled.Add(@{
        Method = $s.Method
        File   = $s.File
        Bytes  = $bytes
    })
}

if ($Failures.Count -gt 0) {
    Write-Output ""
    Write-Output "=== FAILURES ($($Failures.Count)) ==="
    foreach ($f in $Failures) { Write-Output $f }
    exit 1
}

if (-not $BsFrameChecked) { throw "BsFrame UBO was never reflected!" }
if (-not $BsLightsChecked) { throw "BsLights UBO was never reflected!" }

# 4b. Verify exact named BsFrame/BsLights std140 member offsets via unstripped -O0 reflection of deferred.frag
#     and confirm the -O deferredFrag SPIR-V carries the exact same member offset list.
$o0Spv = Join-Path $OutSpvDir "_verify_deferred_o0.spv"
$o0Json = Join-Path $OutSpvDir "_verify_deferred_o0.json"
& $Glslc --target-env=vulkan1.0 -O0 -Werror -I $ShaderDir (Join-Path $ShaderDir "deferred.frag") -o $o0Spv
if ($LASTEXITCODE -ne 0) { throw "Failed -O0 reflection compile of deferred.frag" }
& $SpirvCross $o0Spv --reflect --output $o0Json
if ($LASTEXITCODE -ne 0) { throw "Failed -O0 spirv-cross reflect of deferred.frag" }
$o0Refl = [IO.File]::ReadAllText($o0Json, [Text.Encoding]::UTF8) | ConvertFrom-Json
$o0Frame = $o0Refl.ubos | Where-Object { $_.name -eq "BsFrame" }
$o0Lights = $o0Refl.ubos | Where-Object { $_.name -eq "BsLights" }
if (-not $o0Frame -or [int]$o0Frame.block_size -ne 1792) { throw "BsFrame -O0 size mismatch" }
if (-not $o0Lights -or [int]$o0Lights.block_size -ne 1024) { throw "BsLights -O0 size mismatch" }
$o0FrameType = $o0Refl.types.PSObject.Properties[$o0Frame.type].Value
$memberMap = @{}
foreach ($m in $o0FrameType.members) { $memberMap[$m.name] = [int]$m.offset }
foreach ($k in $ExpectedBsFrameOffsets.Keys) {
    if (-not $memberMap.ContainsKey($k)) { throw "BsFrame missing member '$k'" }
    if ($memberMap[$k] -ne $ExpectedBsFrameOffsets[$k]) {
        throw "BsFrame.$k offset=$($memberMap[$k]), expected $($ExpectedBsFrameOffsets[$k])"
    }
}
$optDefRefl = $ReflByMethod["deferredFrag"]
$optFrame = $optDefRefl.ubos | Where-Object { [int]$_.binding -eq 0 }
$optFrameType = $optDefRefl.types.PSObject.Properties[$optFrame.type].Value
$o0Offs = ($o0FrameType.members | ForEach-Object { [int]$_.offset }) -join ","
$optOffs = ($optFrameType.members | ForEach-Object { [int]$_.offset }) -join ","
if ($o0Offs -ne $optOffs) { throw "BsFrame -O member offsets diverged from -O0!" }
$o0LightsType = $o0Refl.types.PSObject.Properties[$o0Lights.type].Value
$lMap = @{}
foreach ($m in $o0LightsType.members) { $lMap[$m.name] = [int]$m.offset }
if ($lMap["lightHeader"] -ne 0 -or $lMap["lights"] -ne 16 -or $lMap["_pad"] -ne 1008) {
    throw "BsLights member offset mismatch!"
}

# 4c. Verify every VS/FS pipeline pair matches PipelineValidator rules (location, type, flat, no component).
$SpirvDis = Find-VulkanTool "spirv-dis"
function Get-SpvFlatAndComponent([string]$SpvFile) {
    $ErrorActionPreference = "Continue"
    $dis = & $SpirvDis $SpvFile 2>&1
    $drc = $LASTEXITCODE
    $ErrorActionPreference = "Stop"
    if ($drc -ne 0) {
        throw "spirv-dis FAILED [$SpvFile] (exit $drc):`n$($dis | Out-String)"
    }
    $locById = @{}
    $flatIds = @{}
    $compIds = @{}
    $storageById = @{}
    foreach ($line in $dis) {
        if ($line -match '^\s*OpDecorate\s+(%\S+)\s+Location\s+(\d+)') { $locById[$Matches[1]] = [int]$Matches[2] }
        elseif ($line -match '^\s*OpDecorate\s+(%\S+)\s+Flat\b') { $flatIds[$Matches[1]] = $true }
        elseif ($line -match '^\s*OpDecorate\s+(%\S+)\s+Component\b') { $compIds[$Matches[1]] = $true }
        elseif ($line -match '^\s*(%\S+)\s*=\s*OpVariable\s+\S+\s+(Input|Output)\b') { $storageById[$Matches[1]] = $Matches[2] }
    }
    $inFlat = @{}
    $outFlat = @{}
    foreach ($id in $locById.Keys) {
        if ($compIds.ContainsKey($id)) { throw "Forbidden Component decoration in $SpvFile ($id)" }
        $st = $storageById[$id]
        if ($st -eq "Input") { $inFlat[$locById[$id]] = $flatIds.ContainsKey($id) }
        elseif ($st -eq "Output") { $outFlat[$locById[$id]] = $flatIds.ContainsKey($id) }
    }
    return @{ InFlat = $inFlat; OutFlat = $outFlat }
}

$Pairs = @(
    @("shadowTerrainSolidVert", "shadowSolidFrag"),
    @("shadowTerrainVert",      "shadowCutoutFrag"),
    @("shadowTerrainVert",      "shadowColorFrag"),
    @("terrainGbufVert",        "terrainGbufSolidFrag"),
    @("terrainGbufVert",        "terrainGbufCutoutFrag"),
    @("lodGbufVert",            "lodGbufFrag"),
    @("entityGbufVert",         "entityGbufOpaqueFrag"),
    @("entityGbufVert",         "entityGbufCutoutFrag"),
    @("entityGbufVert",         "entityGbufSimpleFrag"),
    @("entityGbufVert",         "entityGbufEmissiveFrag"),
    @("entityShadowVert",       "entityShadowCutoutFrag"),
    @("entityShadowVert",       "shadowSolidFrag"),
    @("blockGbufVert",          "blockGbufFrag"),
    @("posColorGbufVert",       "posColorGbufFrag"),
    @("discardVert",            "discardGbufFrag"),
    @("discardVert",            "discardShadowFrag"),
    @("discardVert",            "discardColorFrag"),
    @("fullscreenVert",         "skyLutFrag"),
    @("fullscreenVert",         "giFrag"),
    @("fullscreenVert",         "volumetricsFrag"),
    @("fullscreenVert",         "deferredFrag"),
    @("waterVert",              "waterFrag"),
    @("waterVert",              "waterDepthFrag"),
    @("fullscreenVert",         "taaFrag"),
    @("fullscreenVert",         "bloomDownFrag"),
    @("fullscreenVert",         "bloomUpFrag"),
    @("fullscreenVert",         "exposureFrag"),
    @("fullscreenVert",         "stylePostFrag"),
    @("fullscreenVert",         "finalFrag"),
    @("fullscreenVert",         "depthClearFrag")
)

$DecCache = @{}
foreach ($pair in $Pairs) {
    $vs = $pair[0]; $fs = $pair[1]
    if (-not $DecCache.ContainsKey($vs)) { $DecCache[$vs] = Get-SpvFlatAndComponent (Join-Path $OutSpvDir "$vs.spv") }
    if (-not $DecCache.ContainsKey($fs)) { $DecCache[$fs] = Get-SpvFlatAndComponent (Join-Path $OutSpvDir "$fs.spv") }
    $vsOuts = @{}
    $vr = $ReflByMethod[$vs]
    if ($vr.PSObject.Properties["outputs"] -and $vr.outputs) {
        foreach ($o in $vr.outputs) { $vsOuts[[int]$o.location] = [string]$o.type }
    }
    $fr = $ReflByMethod[$fs]
    if ($fr.PSObject.Properties["inputs"] -and $fr.inputs) {
        foreach ($inp in $fr.inputs) {
            $loc = [int]$inp.location
            if (-not $vsOuts.ContainsKey($loc)) {
                throw "VS/FS mismatch ($vs -> $fs): missing VS output at location $loc"
            }
            if ($vsOuts[$loc] -ne [string]$inp.type) {
                throw "VS/FS mismatch ($vs -> $fs) loc ${loc}: VS=$($vsOuts[$loc]) FS=$($inp.type)"
            }
            $vf = [bool]$DecCache[$vs].OutFlat[$loc]
            $ff = [bool]$DecCache[$fs].InFlat[$loc]
            if ($vf -ne $ff) {
                throw "VS/FS flat mismatch ($vs -> $fs) loc ${loc}: VS.flat=$vf FS.flat=$ff"
            }
        }
    }
}
Write-Output "[compile-bs-shaders] Verified $($Pairs.Count)/$($Pairs.Count) VS/FS interface pairs (location, type, flat, no component)."

# 5. Generate BloodstreamSpirv.java with chunked String[] Base64 (each literal <= 24,000 chars).
$ChunkChars = 24000
$sb = New-Object System.Text.StringBuilder
[void]$sb.Append("package com.marrow.mc264.bloodstream;`n`n")
[void]$sb.Append("import java.util.Base64;`n`n")
[void]$sb.Append("// Generated by host/src/compile-bs-shaders.ps1 from host/src/mc264/shaders/bs/.`n")
[void]$sb.Append("// Do not edit by hand. All 40 modules are Vulkan 1.0 SPIR-V validated with spirv-val`n")
[void]$sb.Append("// and verified for Metal 3.0 MSL translation via spirv-cross.`n")
[void]$sb.Append("public final class BloodstreamSpirv {`n")
[void]$sb.Append("    private BloodstreamSpirv() {}`n`n")

foreach ($c in $Compiled) {
    $constName = (($c.Method -creplace '([A-Z])', '_$1').ToUpperInvariant()) + "_B64"
    $b64 = [Convert]::ToBase64String($c.Bytes)
    [void]$sb.Append("    // $($c.File) ($($c.Bytes.Length) bytes SPIR-V)`n")
    [void]$sb.Append("    private static final String[] $constName = {`n")
    for ($off = 0; $off -lt $b64.Length; $off += $ChunkChars) {
        $len = [Math]::Min($ChunkChars, $b64.Length - $off)
        $part = $b64.Substring($off, $len)
        $comma = if (($off + $len) -lt $b64.Length) { "," } else { "" }
        [void]$sb.Append("        `"$part`"$comma`n")
    }
    [void]$sb.Append("    };`n`n")
}

[void]$sb.Append("    private static byte[] decode(String[] chunks) {`n")
[void]$sb.Append("        if (chunks.length == 1) {`n")
[void]$sb.Append("            return Base64.getDecoder().decode(chunks[0]);`n")
[void]$sb.Append("        }`n")
[void]$sb.Append("        int total = 0;`n")
[void]$sb.Append("        for (String chunk : chunks) {`n")
[void]$sb.Append("            total += chunk.length();`n")
[void]$sb.Append("        }`n")
[void]$sb.Append("        StringBuilder joined = new StringBuilder(total);`n")
[void]$sb.Append("        for (String chunk : chunks) {`n")
[void]$sb.Append("            joined.append(chunk);`n")
[void]$sb.Append("        }`n")
[void]$sb.Append("        return Base64.getDecoder().decode(joined.toString());`n")
[void]$sb.Append("    }`n`n")

foreach ($c in $Compiled) {
    $constName = (($c.Method -creplace '([A-Z])', '_$1').ToUpperInvariant()) + "_B64"
    [void]$sb.Append("    public static byte[] $($c.Method)() {`n")
    [void]$sb.Append("        return decode($constName);`n")
    [void]$sb.Append("    }`n`n")
}

[void]$sb.Append("}`n")

$utf8NoBom = New-Object System.Text.UTF8Encoding($false)
[IO.File]::WriteAllText($JavaOut, $sb.ToString(), $utf8NoBom)

$javaSize = (Get-Item -LiteralPath $JavaOut).Length
Write-Output ""
Write-Output "[compile-bs-shaders] OK: 40/40 shaders, $TotalBytes B total SPIR-V, BsFrame=1792B, BsLights=1024B -> $JavaOut ($javaSize B)"