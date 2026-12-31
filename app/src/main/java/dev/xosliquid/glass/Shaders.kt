/*
 * SDF, refraction curve, dispersion and directional rim ported from
 * Kyant0/AndroidLiquidGlass (Copyright 2025 Kyant, Apache License 2.0),
 * folded into one paint shader so it can run inside a background Drawable.
 */
package dev.xosliquid.glass

object Shaders {
    const val GLASS = """
uniform shader backdrop;            // wallpaper, in screen coordinates
uniform float2 size;
uniform float2 origin;              // drawable position on screen
uniform float radius;
uniform float refractionHeight;
uniform float refractionAmount;     // negative: samples inward
uniform float depthEffect;
uniform float chromaticAberration;
uniform float backdropAlpha;
layout(color) uniform half4 surface;
layout(color) uniform half4 tint;
layout(color) uniform half4 fill;
uniform float fillTop;              // liquid level in px; >= size.y when unused
uniform float fillLens;
uniform float glow;
uniform float2 touch;
uniform float rimWidth;
uniform float rimAlpha;
uniform float lightAngle;
uniform float falloff;

float sdRoundedRect(float2 coord, float2 halfSize, float r) {
    float2 cornerCoord = abs(coord) - (halfSize - float2(r));
    float outside = length(max(cornerCoord, 0.0)) - r;
    float inside = min(max(cornerCoord.x, cornerCoord.y), 0.0);
    return outside + inside;
}
float2 gradSdRoundedRect(float2 coord, float2 halfSize, float r) {
    float2 cornerCoord = abs(coord) - (halfSize - float2(r));
    if (cornerCoord.x >= 0.0 || cornerCoord.y >= 0.0) {
        return sign(coord) * normalize(max(cornerCoord, 0.0));
    } else {
        float gradX = step(cornerCoord.y, cornerCoord.x);
        return sign(coord) * float2(gradX, 1.0 - gradX);
    }
}
float circleMap(float x) {
    return 1.0 - sqrt(1.0 - x * x);
}
float3 sampleAt(float2 p) {
    return float3(backdrop.eval(origin + p).rgb);
}
half4 over(half4 dst, half4 color, float amount) {
    float a = clamp(float(color.a) * amount, 0.0, 1.0);
    return half4(color.rgb * a, a) + dst * (1.0 - a);
}

half4 main(float2 coord) {
    float2 halfSize = size * 0.5;
    float2 c = coord - halfSize;
    float sd = sdRoundedRect(c, halfSize, radius);
    float mask = 1.0 - smoothstep(-0.5, 0.5, sd);
    if (mask <= 0.0) return half4(0.0);

    float gradRadius = min(radius * 1.5, min(halfSize.x, halfSize.y));
    float2 grad = gradSdRoundedRect(c, halfSize, gradRadius);
    float2 p = coord;
    float2 spread = float2(0.0);
    if (-sd < refractionHeight) {
        float d = circleMap(1.0 - -min(sd, 0.0) / refractionHeight) * refractionAmount;
        float2 dir = normalize(grad + depthEffect * normalize(c + float2(0.001)));
        p += d * dir;
        spread = d * dir * chromaticAberration * ((c.x * c.y) / (halfSize.x * halfSize.y));
    }
    // Liquid surface lenses the backdrop either side of the fill level.
    float level = abs(coord.y - fillTop);
    if (fillTop < size.y && level < fillLens) {
        p.y += circleMap(1.0 - level / fillLens) * fillLens * (coord.y < fillTop ? 1.0 : -1.0);
    }

    float3 bg = sampleAt(p);
    if (spread != float2(0.0)) {
        float3 red = sampleAt(p + spread);
        float3 orange = sampleAt(p + spread * (2.0 / 3.0));
        float3 yellow = sampleAt(p + spread * (1.0 / 3.0));
        float3 cyan = sampleAt(p - spread * (1.0 / 3.0));
        float3 blue = sampleAt(p - spread * (2.0 / 3.0));
        float3 purple = sampleAt(p - spread);
        bg = float3(
            (red.r + orange.r + yellow.r) / 3.5 + purple.r / 7.0,
            orange.g / 7.0 + (yellow.g + bg.g + cyan.g) / 3.5,
            (cyan.b + blue.b + purple.b) / 3.0);
    }
    // vibrancy(): saturation 1.5
    float luma = dot(bg, float3(0.213, 0.715, 0.072));
    bg = clamp(mix(float3(luma), bg, 1.5), 0.0, 1.0);

    half4 color = half4(half3(bg) * backdropAlpha, backdropAlpha);
    color = over(color, surface, 1.0);
    color = over(color, tint, 1.0);
    if (fillTop < size.y) {
        color = over(color, fill, smoothstep(-1.0, 1.0, coord.y - fillTop));
        float line = (1.0 - smoothstep(0.0, rimWidth * 2.0, level)) * 0.35;
        color = over(color, half4(1.0), line);
    }
    float light = glow * 0.05 * smoothstep(size.y * 1.5, 0.0, distance(coord, touch));
    color = over(color, half4(1.0), light);

    float2 normal = float2(cos(lightAngle), sin(lightAngle));
    float rim = (1.0 - smoothstep(0.0, rimWidth, -sd)) * pow(abs(dot(grad, normal)), falloff) * rimAlpha;
    color = over(color, half4(1.0), rim);
    return color * mask;            // premultiplied
}"""
}
