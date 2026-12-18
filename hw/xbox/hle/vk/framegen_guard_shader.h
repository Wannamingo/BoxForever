/* Screen-space protection for the ZeroFG midpoint. */
#pragma once

static constexpr char HleFrameGenGuardSource[] = R"glsl(
#version 450

layout(local_size_x = 8, local_size_y = 8) in;
layout(set = 0, binding = 0) uniform sampler2D previousPicture;
layout(set = 0, binding = 1) uniform sampler2D currentPicture;
layout(set = 0, binding = 2, rgb10_a2) uniform image2D midpoint;
layout(set = 0, binding = 3, std430) buffer SceneFlags { uint fallback[]; };
layout(push_constant) uniform Work { uint frameSlot; uint classify; };

shared uint changes[64];

float colorDistance(vec3 a, vec3 b)
{
    vec3 d = abs(a - b);
    return max(max(d.r, d.g), d.b);
}

vec3 previousAt(ivec2 p) { return texelFetch(previousPicture, p, 0).rgb; }
vec3 currentAt(ivec2 p) { return texelFetch(currentPicture, p, 0).rgb; }

void classifyScene(ivec2 size)
{
    uint lane = gl_LocalInvocationIndex;
    uvec2 cell = gl_LocalInvocationID.xy * 2u;
    uint changed = 0u;
    for (uint i = 0u; i < 4u; ++i) {
        ivec2 sampleCell = ivec2(cell + uvec2(i & 1u, i >> 1u));
        ivec2 p = (sampleCell * 2 + 1) * size / 32;
        changed += uint(colorDistance(previousAt(p), currentAt(p)) >= 22.0 / 255.0);
    }
    changes[lane] = changed;
    barrier();
    for (uint step = 32u; step != 0u; step >>= 1u) {
        if (lane < step) changes[lane] += changes[lane + step];
        barrier();
    }
    // A broad change is more likely to produce visible geometry warping than a useful midpoint.
    if (lane == 0u) fallback[frameSlot] = uint(changes[0] >= 30u);
}

bool stableEdgeNear(ivec2 p, ivec2 size, vec3 current)
{
    const ivec2 offsets[4] = ivec2[](ivec2(-2, 0), ivec2(2, 0), ivec2(0, -2), ivec2(0, 2));
    for (int i = 0; i < 4; ++i) {
        ivec2 q = clamp(p + offsets[i], ivec2(0), size - 1);
        vec3 edge = currentAt(q);
        if (colorDistance(edge, current) > 0.16 && colorDistance(edge, previousAt(q)) < 0.065)
            return true;
    }
    return false;
}

void main()
{
    ivec2 size = textureSize(currentPicture, 0);
    if (classify != 0u) {
        classifyScene(size);
        return;
    }
    ivec2 p = ivec2(gl_GlobalInvocationID.xy);
    if (any(greaterThanEqual(p, size))) return;

    vec3 current = currentAt(p);
    if (fallback[frameSlot] != 0u) {
        imageStore(midpoint, p, vec4(current, 1));
        return;
    }

    // Preserve screen-space details present at the same location in both guest frames.
    // Nearby stable edges also cover the fringes of a displaced or split HUD element.
    float motion = colorDistance(current, previousAt(p));
    float error = colorDistance(current, imageLoad(midpoint, p).rgb);
    if ((motion < 0.085 && error > max(0.032, motion * 1.15)) ||
        (error > 0.10 && stableEdgeNear(p, size, current))) {
        imageStore(midpoint, p, vec4(current, 1));
    }
}
)glsl";
