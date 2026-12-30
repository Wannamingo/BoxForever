/* Screen-space protection for the ZeroFG midpoint. */
#pragma once

static constexpr char HleFrameGenGuardSource[] = R"glsl(
#version 450

layout(local_size_x = 8, local_size_y = 8) in;
layout(set = 0, binding = 0) uniform sampler2D previousPicture;
layout(set = 0, binding = 1) uniform sampler2D currentPicture;
layout(set = 0, binding = 2, rgb10_a2) uniform image2D midpoint;
layout(set = 0, binding = 3, std430) buffer SceneFlags { uint fallback[]; };
layout(set = 0, binding = 4) uniform sampler2D reducedPicture;
layout(push_constant) uniform Work { uint frameSlot; uint classify; uint reduced; };

shared uvec4 changes[64];
// x = low-chroma brightness changes, y = neither such a change nor local motion.
shared uvec2 lighting[64];

float colorDistance(vec3 a, vec3 b)
{
    vec3 d = abs(a - b);
    return max(max(d.r, d.g), d.b);
}

vec3 previousAt(ivec2 p) { return texelFetch(previousPicture, p, 0).rgb; }
vec3 currentAt(ivec2 p) { return texelFetch(currentPicture, p, 0).rgb; }

// A moving edge may leave the current pixel but remain nearby. The 16x16
// sample grid is inset at least 15 texels on a 640x480 input.
bool nearbyMatch(ivec2 p, vec3 current)
{
    const ivec2 offsets[8] = ivec2[](ivec2(3, 0), ivec2(-3, 0), ivec2(0, 3), ivec2(0, -3),
                                     ivec2(8, 0), ivec2(-8, 0), ivec2(0, 8), ivec2(0, -8));
    for (int i = 0; i < 8; ++i) {
        if (colorDistance(previousAt(p + offsets[i]), current) <= 16.0 / 255.0) return true;
    }
    return false;
}

void classifyScene(ivec2 size)
{
    uint lane = gl_LocalInvocationIndex;
    uvec2 cell = gl_LocalInvocationID.xy * 2u;
    // The outer sample is at least nine texels from either edge.
    // Motion and exposure are classified on the full input in both modes.
    bool checkMotion = all(greaterThanEqual(size, ivec2(288)));
    uvec4 counts = uvec4(0u);
    uvec2 light = uvec2(0u);
    for (uint i = 0u; i < 4u; ++i) {
        ivec2 sampleCell = ivec2(cell + uvec2(i & 1u, i >> 1u));
        ivec2 p = (sampleCell * 2 + 1) * size / 32;
        vec3 current = currentAt(p);
        vec3 previous = previousAt(p);
        float delta = colorDistance(previous, current);
        bool changed = delta >= 22.0 / 255.0;
        counts.x += uint(changed);
        if (checkMotion) {
            counts.y += uint(delta <= 8.0 / 255.0);
            counts.z += uint(delta >= 128.0 / 255.0);
            if (changed) {
                bool local = nearbyMatch(p, current);
                counts.w += uint(local);
                vec3 d = current - previous;
                float spread = max(max(d.r, d.g), d.b) - min(min(d.r, d.g), d.b);
                bool neutral = delta <= 90.5 / 255.0 && spread <= 20.5 / 255.0;
                light.x += uint(neutral);
                light.y += uint(!local && !neutral);
            }
        }
    }
    changes[lane] = counts;
    lighting[lane] = light;
    barrier();
    for (uint step = 32u; step != 0u; step >>= 1u) {
        if (lane < step) {
            changes[lane] += changes[lane + step];
            lighting[lane] += lighting[lane + step];
        }
        barrier();
    }
    if (lane == 0u) {
        // The original motion exception requires a stable majority
        // and local matches explain at least half the changed samples.
        uvec4 s = changes[0];
        bool motion = checkMotion && s.x < 56u && s.y >= 144u && s.z <= 10u &&
                      2u * s.w >= s.x && s.x - s.w <= 20u;
        // Tunnel lights can dim a surface without moving its edges.
        // Require independent evidence of motion and many stable anchors.
        // Hard cuts and global flashes must still copy the current frame.
        bool reject = s.x >= 30u && !motion;
        bool exposure = checkMotion && s.x <= 80u && s.y >= 120u &&
                        s.z <= 8u && 3u * s.w >= s.x &&
                        3u * lighting[0].x >= s.x && lighting[0].y <= 20u;
        fallback[frameSlot] = reject ? (exposure ? 2u : 1u) : 0u;
    }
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

// A thin bright stroke anchored to the same pixels in both source frames
// is a better HUD candidate than a large or moving highlight.
bool stableHudStroke(ivec2 p, ivec2 size, vec3 current, vec3 previous)
{
    const vec3 luma = vec3(0.2126, 0.7152, 0.0722);
    float bright = max(max(current.r, current.g), current.b);
    if (bright < 0.60 || colorDistance(current, previous) > 0.055) return false;
    float center = dot(current, luma);
    float oldCenter = dot(previous, luma);
    const ivec2 axes[2] = ivec2[](ivec2(2, 0), ivec2(0, 2));
    for (int i = 0; i < 2; ++i) {
        ivec2 a = p - axes[i], b = p + axes[i];
        if (any(lessThan(a, ivec2(0))) || any(greaterThanEqual(b, size))) continue;
        float surround = max(dot(currentAt(a), luma), dot(currentAt(b), luma));
        if (center - surround < 0.14) continue;
        float oldSurround = max(dot(previousAt(a), luma), dot(previousAt(b), luma));
        if (oldCenter - oldSurround >= 0.14) return true;
    }
    return false;
}

// The reduced flow grid can mix unrelated colours across a thin edge.
// Fade in motion smoothly. If the estimate leaves the temporal RGB range,
// move along one RGB vector toward the current pixel to avoid hue shifts.
vec3 refineReduced(vec3 previous, vec3 current, vec3 estimate, float motion)
{
    vec3 bounded = clamp(estimate, min(previous, current), max(previous, current));
    float excursion = colorDistance(estimate, bounded);
    float confidence = 0.95 - 0.65 * min(1.0, excursion * (255.0 / 40.0));
    float weight = smoothstep(2.0 / 255.0, 42.0 / 255.0, motion) * confidence;
    return mix(current, estimate, weight);
}

// The reduced grid can turn a moving high-contrast step into two faint
// edges. Favor the nearer source only when the two distances differ.
// Compress the remaining RGB overshoot outside a small tolerance, leaving
// room for new detail between the endpoints. No extra texture lookups.
vec3 refineContour(vec3 previous, vec3 current, vec3 mid, float motion)
{
    float bias = colorDistance(mid, previous) - colorDistance(mid, current);
    float strength = smoothstep(32.0 / 255.0, 96.0 / 255.0, motion);
    float weight = 0.36 * strength * smoothstep(0.0, 48.0 / 255.0, abs(bias));
    vec3 nearer = bias < 0.0 ? previous : current;
    vec3 result = mix(mid, nearer, weight);

    vec3 margin = vec3(5.0 / 255.0);
    vec3 limit = clamp(result, min(previous, current) - margin,
                               max(previous, current) + margin);
    return mix(limit, result, 0.20);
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
    if (fallback[frameSlot] == 1u) {
        imageStore(midpoint, p, vec4(current, 1));
        return;
    }

    // Preserve screen-space details present at the same location in both guest frames.
    // Nearby stable edges also cover the fringes of a displaced or split HUD element.
    vec3 previous = previousAt(p);
    float motion = colorDistance(current, previous);
    // Keep stationary details at the original resolution. Only moving pixels
    // use the lower-resolution midpoint. The cut and HUD tests stay full size.
    if (reduced != 0u && motion <= 2.0 / 255.0) {
        imageStore(midpoint, p, vec4(current, 1));
        return;
    }
    vec3 estimate = reduced != 0u ?
        textureLod(reducedPicture, (vec2(p) + 0.5) / vec2(size), 0.0).rgb : imageLoad(midpoint, p).rgb;
    float error = colorDistance(current, estimate);
    if ((motion < 0.085 && error > max(0.032, motion * 1.15)) ||
        (error > 0.022 && stableHudStroke(p, size, current, previous)) ||
        (error > 0.10 && stableEdgeNear(p, size, current))) {
        imageStore(midpoint, p, vec4(current, 1));
    } else if (reduced != 0u) {
        vec3 refined = refineReduced(previous, current, estimate, motion);
        if (all(equal(size, ivec2(640, 480)))) {
            refined = refineContour(previous, current, refined, motion);
        }
        imageStore(midpoint, p, vec4(refined, 1));
    }
}
)glsl";
