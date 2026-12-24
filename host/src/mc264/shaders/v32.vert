#version 450
layout(location = 0) in vec3 inPos;
layout(location = 1) in vec4 inOctNormTan;
layout(location = 2) in vec2 inUv;
layout(location = 3) in uvec4 inJoints;
layout(location = 4) in vec4 inWeights;

layout(set = 0, binding = 0, std140) uniform FrameUbo {
    mat4 viewProj;
    vec4 camPosFov;
    vec4 viewportTimePt;
    vec4 camRotRd;
    vec4 pad;
} u0;

// 256 row-major 3x4 bone matrices (3 vec4 rows per bone = 768 vec4 = 12,288 B).
// Initialized to identity so rigid Vertex32 (joints[0]=0, weights=[1,0,0,0]) and
// skinned .bbmodel/.glb meshes share one canonical pipeline with zero branching.
layout(set = 0, binding = 2, std140) uniform BonesUbo {
    vec4 rows[768];
} u2;

layout(push_constant) uniform Push {
    mat4 model;     // camera-relative translation in column 3 (f64-subtracted on CPU)
    vec4 tint;      // unpacked RGBA8 instance tint
    vec4 uvRect;    // normalized [u0, v0, u1, v1] atlas sub-rectangle
    uvec4 flagsPad; // x = effective MESH_FLAG_* bitmask (mesh upload | instance meta[2])
} pc;

layout(location = 0) out vec2 vUv;
layout(location = 1) out vec3 vNormal;
layout(location = 2) out vec4 vTint;
layout(location = 3) out vec3 vWorldRel;
layout(location = 4) flat out uint vFlags;

vec3 octDecode(vec2 e) {
    vec3 v = vec3(e.xy, 1.0 - abs(e.x) - abs(e.y));
    if (v.z < 0.0) {
        vec2 s = vec2(v.x >= 0.0 ? 1.0 : -1.0, v.y >= 0.0 ? 1.0 : -1.0);
        v.xy = (1.0 - abs(v.yx)) * s;
    }
    return normalize(v);
}

vec3 applyBonePos(uint b, vec4 p) {
    uint i = (b & 255u) * 3u;
    return vec3(dot(u2.rows[i], p), dot(u2.rows[i + 1u], p), dot(u2.rows[i + 2u], p));
}

vec3 applyBoneDir(uint b, vec3 d) {
    uint i = (b & 255u) * 3u;
    return vec3(dot(u2.rows[i].xyz, d), dot(u2.rows[i + 1u].xyz, d), dot(u2.rows[i + 2u].xyz, d));
}

void main() {
    vec4 lp = vec4(inPos, 1.0);
    vec3 ln = octDecode(inOctNormTan.xy);
    vec3 sp = applyBonePos(inJoints.x, lp) * inWeights.x
            + applyBonePos(inJoints.y, lp) * inWeights.y
            + applyBonePos(inJoints.z, lp) * inWeights.z
            + applyBonePos(inJoints.w, lp) * inWeights.w;
    vec3 sn = applyBoneDir(inJoints.x, ln) * inWeights.x
            + applyBoneDir(inJoints.y, ln) * inWeights.y
            + applyBoneDir(inJoints.z, ln) * inWeights.z
            + applyBoneDir(inJoints.w, ln) * inWeights.w;
    vec4 worldRel = pc.model * vec4(sp, 1.0);
    gl_Position = u0.viewProj * worldRel;
    vWorldRel = worldRel.xyz;
    vNormal = normalize(mat3(pc.model) * sn);
    vUv = mix(pc.uvRect.xy, pc.uvRect.zw, inUv);
    vTint = pc.tint;
    vFlags = pc.flagsPad.x;
}
