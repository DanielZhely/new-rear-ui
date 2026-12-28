package com.newrearui.launcher.rear

import android.graphics.RuntimeShader

/**
 * The GLASS theme's refraction, as shaders.
 *
 * ---------------------------------------------------------------------------------
 * The AGSL below is from AndroidLiquidGlass (the `backdrop` library) by Kyant0,
 * https://github.com/Kyant0/AndroidLiquidGlass, used under the Apache License 2.0:
 *
 *   Copyright 2025 Kyant
 *
 *   Licensed under the Apache License, Version 2.0 (the "License");
 *   you may not use this file except in compliance with the License.
 *   You may obtain a copy of the License at
 *
 *       http://www.apache.org/licenses/LICENSE-2.0
 *
 *   Unless required by applicable law or agreed to in writing, software
 *   distributed under the License is distributed on an "AS IS" BASIS,
 *   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *   See the License for the specific language governing permissions and
 *   limitations under the License.
 * ---------------------------------------------------------------------------------
 *
 * TAKEN AS SHADERS RATHER THAN AS THE LIBRARY, and that is not a shortcut. The library
 * is Compose Multiplatform; this app is Views and Canvas from top to bottom, with a
 * 6000-line onDraw that positions everything by hand against a 904x572 panel. Adding
 * Compose to reach two shader strings would be the tail wagging a fairly large dog. The
 * effect itself is self-contained AGSL and ports across untouched — which is the whole
 * argument for the effect having been written that way.
 *
 * HOW IT WORKS, because it is not a blur and reads oddly if you expect one. The shader
 * is handed the BACKDROP as `content` and, for every pixel inside a rounded rectangle,
 * works out how far it is from the edge using a signed distance field. Near the edge it
 * bends the sample position along the edge's own gradient, so what is behind the pane is
 * displaced outward the way it would be through a thick lens. In the middle, where the
 * distance exceeds `refractionHeight`, it samples straight through and the pane is
 * simply transparent. All of the effect therefore lives in a band around the border,
 * which is exactly where a real piece of glass shows you it is there.
 *
 * WHICH MEANS IT NEEDS SOMETHING BEHIND IT. Over flat black the refraction is invisible —
 * bending nothing gives you nothing — so a glass pane on this panel also carries a tint
 * and a lit edge, and the panes are placed where there is something to bend: the notices
 * over the readout, the slider over the bars, the charging cell over the record.
 */
object Glass {

    /**
     * Shared by both shaders: the distance to a rounded rectangle, and its gradient.
     *
     * The gradient is what the refraction bends ALONG and what the highlight measures its
     * angle against, so the two agree about where the edge is by construction.
     */
    private const val SDF = """
float radiusAt(float2 coord, float4 radii) {
    if (coord.x >= 0.0) {
        if (coord.y <= 0.0) return radii.y;
        else return radii.z;
    } else {
        if (coord.y <= 0.0) return radii.x;
        else return radii.w;
    }
}

float sdRoundedRect(float2 coord, float2 halfSize, float radius) {
    float2 cornerCoord = abs(coord) - (halfSize - float2(radius));
    float outside = length(max(cornerCoord, 0.0)) - radius;
    float inside = min(max(cornerCoord.x, cornerCoord.y), 0.0);
    return outside + inside;
}

float2 gradSdRoundedRect(float2 coord, float2 halfSize, float radius) {
    float2 cornerCoord = abs(coord) - (halfSize - float2(radius));
    if (cornerCoord.x > 0.0 || cornerCoord.y > 0.0) {
        float2 q = max(cornerCoord, 0.0);
        float l = length(q);
        if (l > 0.0001) {
            return sign(coord) * (q / l);
        }
    }
    float gradX = step(cornerCoord.y, cornerCoord.x);
    return sign(coord) * float2(gradX, 1.0 - gradX);
}

// Smooth interior normal for large refractive panes: grows its sampling radius smoothly with
// interior depth so the 45-degree corner miter crease completely vanishes on large cards & tiles.
float2 smoothGradSdRoundedRect(float2 coord, float2 halfSize, float radius, float sd) {
    float eps = clamp(-sd * 0.60 + 1.0, 1.0, 26.0);
    float dx = sdRoundedRect(coord + float2(eps, 0.0), halfSize, radius)
             - sdRoundedRect(coord - float2(eps, 0.0), halfSize, radius);
    float dy = sdRoundedRect(coord + float2(0.0, eps), halfSize, radius)
             - sdRoundedRect(coord - float2(0.0, eps), halfSize, radius);
    float2 g = float2(dx, dy);
    float gl = length(g);
    return gl > 0.0001 ? (g / gl) : float2(0.0, 1.0);
}"""

    /** HyperOS 4 uniform all-around optical refraction lens: smooth curving on all 4 sides & corners. */
    private const val REFRACTION = """
uniform shader content;

uniform float2 size;
uniform float2 offset;
uniform float4 cornerRadii;
uniform float refractionHeight;
uniform float refractionAmount;
uniform float depthEffect;
uniform float edgeMask;
uniform float outlineStrength;
layout(color) uniform half4 outlineColor;
uniform float opaqueness;
layout(color) uniform half4 opaqueColor;

$SDF

float circleMap(float x) {
    float c = clamp(x, 0.0, 0.985);
    return 1.0 - sqrt(max(0.0, 1.0 - c * c));
}

half4 applyGlassOpaque(half4 color, float edgeFrac) {
    float opq = clamp(opaqueness, 0.0, 1.0);
    if (opq > 0.002) {
        // Keep a subtle refracted rim whisper along the curved bevel while matching exact slider opaqueness.
        float bevelKeep = 1.0 - 0.22 * edgeFrac * (1.0 - opq);
        color.rgb = mix(color.rgb, opaqueColor.rgb, half(opq * bevelKeep));
    }
    return color;
}

half4 main(float2 coord) {
    float2 halfSize = size * 0.5;
    float2 centeredCoord = (coord + offset) - halfSize;
    float radius = min(radiusAt(centeredCoord, cornerRadii), min(halfSize.x, halfSize.y));
    float sd = sdRoundedRect(centeredCoord, halfSize, radius);
    float aa = edgeMask > 0.5 ? (1.0 - smoothstep(-0.85, 0.85, sd)) : 1.0;
    if (aa <= 0.001) {
        return half4(0.0);
    }
    if (refractionHeight <= 0.001 || -sd >= refractionHeight) {
        return applyGlassOpaque(content.eval(coord), 0.0) * aa;
    }
    float sdClamped = min(sd, 0.0);
    float edgeFrac = clamp(1.0 - (-sdClamped / refractionHeight), 0.0, 1.0);
    float smoothFrac = edgeFrac * edgeFrac * (3.0 - 2.0 * edgeFrac);
    float curve = circleMap(smoothFrac * 0.95);
    float d = curve * refractionAmount;
    // Smooth seam-free normal across all 4 sides, corners, and interior diagonals.
    float2 grad = smoothGradSdRoundedRect(centeredCoord, halfSize, radius, sdClamped);

    float2 refractedCoord = coord + d * grad;
    half4 color = applyGlassOpaque(content.eval(refractedCoord), smoothFrac);
    // Physical optical bevel catchlight + Fresnel depth inside the curved glass (matches glass clock).
    float specTop = pow(clamp(dot(grad, float2(-0.45, -0.89)), 0.0, 1.0), 2.2);
    float specBot = pow(clamp(dot(grad, float2(0.45, 0.89)), 0.0, 1.0), 3.0) * 0.45;
    float shoulder = smoothstep(0.18, 0.94, smoothFrac);
    float outScale = clamp(outlineStrength, 0.0, 2.0);
    color.rgb *= 1.0 - 0.11 * shoulder * (1.0 - specTop) + 0.16 * specTop * shoulder * outScale;
    float rimEdge = smoothstep(0.74, 0.99, smoothFrac);
    float glint = (0.24 * specTop + 0.11 * specBot + 0.035 * rimEdge) * shoulder * outScale;
    color.rgb += outlineColor.rgb * half(glint);
    return color * aa;
}"""

    /**
     * HyperOS 4 uniform all-around optical refraction + prismatic dispersion:
     * bends and splits light evenly across ALL 4 sides and ALL 4 corners (never corner-only).
     */
    internal const val DISPERSION = """
uniform shader content;

uniform float2 size;
uniform float2 offset;
uniform float4 cornerRadii;
uniform float refractionHeight;
uniform float refractionAmount;
uniform float depthEffect;
uniform float chromaticAberration;
uniform float edgeMask;
uniform float outlineStrength;
layout(color) uniform half4 outlineColor;
uniform float opaqueness;
layout(color) uniform half4 opaqueColor;

$SDF

float circleMap(float x) {
    float c = clamp(x, 0.0, 0.985);
    return 1.0 - sqrt(max(0.0, 1.0 - c * c));
}

half4 applyGlassOpaque(half4 color, float edgeFrac) {
    float opq = clamp(opaqueness, 0.0, 1.0);
    if (opq > 0.002) {
        float bevelKeep = 1.0 - 0.22 * edgeFrac * (1.0 - opq);
        color.rgb = mix(color.rgb, opaqueColor.rgb, half(opq * bevelKeep));
    }
    return color;
}

half4 main(float2 coord) {
    float2 halfSize = size * 0.5;
    float2 centeredCoord = (coord + offset) - halfSize;
    float radius = min(radiusAt(centeredCoord, cornerRadii), min(halfSize.x, halfSize.y));
    float sd = sdRoundedRect(centeredCoord, halfSize, radius);
    float aa = edgeMask > 0.5 ? (1.0 - smoothstep(-0.85, 0.85, sd)) : 1.0;
    if (aa <= 0.001) {
        return half4(0.0);
    }
    if (refractionHeight <= 0.001 || -sd >= refractionHeight) {
        return applyGlassOpaque(content.eval(coord), 0.0) * aa;
    }
    float sdClamped = min(sd, 0.0);
    float edgeFrac = clamp(1.0 - (-sdClamped / refractionHeight), 0.0, 1.0);
    float smoothFrac = edgeFrac * edgeFrac * (3.0 - 2.0 * edgeFrac);
    float curve = circleMap(smoothFrac * 0.95);
    float d = curve * refractionAmount;
    float2 grad = smoothGradSdRoundedRect(centeredCoord, halfSize, radius, sdClamped);

    float2 refractedCoord = coord + d * grad;
    // Uniform 360-degree prismatic dispersion around the entire edge, never vanishing on straight sides.
    float dispersionIntensity = chromaticAberration * 0.36 * curve;
    float2 dispersedCoord = d * grad * dispersionIntensity;

    half4 color = half4(0.0);

    half4 red = content.eval(refractedCoord + dispersedCoord);
    color.r += red.r / 3.5;
    color.a += red.a / 7.0;

    half4 orange = content.eval(refractedCoord + dispersedCoord * (2.0 / 3.0));
    color.r += orange.r / 3.5;
    color.g += orange.g / 7.0;
    color.a += orange.a / 7.0;

    half4 yellow = content.eval(refractedCoord + dispersedCoord * (1.0 / 3.0));
    color.r += yellow.r / 3.5;
    color.g += yellow.g / 3.5;
    color.a += yellow.a / 7.0;

    half4 green = content.eval(refractedCoord);
    color.g += green.g / 3.5;
    color.a += green.a / 7.0;

    half4 cyan = content.eval(refractedCoord - dispersedCoord * (1.0 / 3.0));
    color.g += cyan.g / 3.5;
    color.b += cyan.b / 3.0;
    color.a += cyan.a / 7.0;

    half4 blue = content.eval(refractedCoord - dispersedCoord * (2.0 / 3.0));
    color.b += blue.b / 3.0;
    color.a += blue.a / 7.0;

    half4 purple = content.eval(refractedCoord - dispersedCoord);
    color.r += purple.r / 7.0;
    color.b += purple.b / 3.0;
    color.a += purple.a / 7.0;

    color = applyGlassOpaque(color, smoothFrac);

    float specTop = pow(clamp(dot(grad, float2(-0.45, -0.89)), 0.0, 1.0), 2.2);
    float specBot = pow(clamp(dot(grad, float2(0.45, 0.89)), 0.0, 1.0), 3.0) * 0.45;
    float shoulder = smoothstep(0.18, 0.94, smoothFrac);
    float outScale = clamp(outlineStrength, 0.0, 2.0);
    color.rgb *= 1.0 - 0.11 * shoulder * (1.0 - specTop) + 0.16 * specTop * shoulder * outScale;
    float rimEdge = smoothstep(0.74, 0.99, smoothFrac);
    float glint = (0.24 * specTop + 0.11 * specBot + 0.035 * rimEdge) * shoulder * outScale;
    color.rgb += outlineColor.rgb * half(glint);
    return color * aa;
}"""

    /**
     * HyperOS 4 uniform 360-degree luminous glass bevel for held thumbs & rounded controls
     * (even luminous rim all around with subtle natural top-edge lift, no dark dead halves).
     */
    internal const val AMBIENT = """
uniform float2 size;
uniform float4 cornerRadii;
layout(color) uniform half4 color;
uniform float angle;
uniform float falloff;

$SDF

half4 main(float2 coord) {
    float2 halfSize = size * 0.5;
    float2 centeredCoord = coord - halfSize;
    float radius = min(radiusAt(centeredCoord, cornerRadii), min(halfSize.x, halfSize.y));

    float2 grad = gradSdRoundedRect(centeredCoord, halfSize, radius);
    float topLift = clamp(-grad.y * 0.5 + 0.5, 0.0, 1.0);
    float bounce = pow(clamp(grad.y * 0.5 + 0.5, 0.0, 1.0), 2.5) * 0.35;
    float cornerSheen = abs(grad.x * grad.y) * 0.25;
    float intensity = 0.24 + 0.56 * pow(topLift, 1.4) + bounce + cornerSheen;
    return color * clamp(intensity, 0.0, 1.0);
}"""

    /**
     * HyperOS 4 smooth 360-degree crystalline edge catchlight: catches ambient light naturally
     * across all 4 edges and corners without looking like a flat painted outline.
     */
    internal const val HIGHLIGHT = """
uniform float2 size;
uniform float4 cornerRadii;
layout(color) uniform half4 color;
uniform float angle;
uniform float falloff;

$SDF

half4 main(float2 coord) {
    float2 halfSize = size * 0.5;
    float2 centeredCoord = coord - halfSize;
    float radius = min(radiusAt(centeredCoord, cornerRadii), min(halfSize.x, halfSize.y));

    float2 grad = gradSdRoundedRect(centeredCoord, halfSize, radius);
    float topLift = clamp(-grad.y * 0.5 + 0.5, 0.0, 1.0);
    float bounce = pow(clamp(grad.y * 0.5 + 0.5, 0.0, 1.0), 2.5) * 0.35;
    float cornerSheen = abs(grad.x * grad.y) * 0.28;
    float intensity = 0.28 + 0.52 * pow(topLift, 1.4) + bounce + cornerSheen;
    return color * clamp(intensity, 0.0, 1.0);
}"""

    /**
     * A ring of glass, bent through the distance field of an annulus.
     *
     * THE ONE SHAPE HERE THAT IS EASIER THAN A RECTANGLE. Every other pane is a rounded
     * rect and needs the reference's SDF to know where its edges are; a ring's distance
     * field is one line — how far you are from the circle, less half the band's thickness
     * — and its gradient is the direction away from that circle, which is just the radial
     * unit vector with a sign on it. Letterforms had to have their field measured into a
     * texture; this one is arithmetic.
     *
     * The band masks ITSELF rather than being clipped to a path. A clip on a hardware
     * canvas is not anti-aliased, and a ring is nothing but curved edge — two of them —
     * so a clipped one would be a staircase all the way round. Feathering the coverage in
     * the shader costs nothing and comes out smooth.
     *
     * No dispersion: the buttons split no light — see BUTTON_ABERRATION — and the rings
     * are asked to be the same material as the buttons.
     */
    private val RING_LENS = """
uniform shader content;

uniform float2 center;
uniform float ringRadius;
uniform float halfThickness;
uniform float refractionHeight;
uniform float refractionAmount;
layout(color) uniform half4 tint;
uniform float opaqueness;
layout(color) uniform half4 opaqueColor;

float sdRing(float2 p, float r, float t) {
    return abs(length(p) - r) - t;
}

float2 gradSdRing(float2 p, float r) {
    float l = length(p);
    if (l < 0.0001) {
        return float2(0.0, 1.0);
    }
    return sign(l - r) * (p / l);
}

float circleMap(float x) {
    float c = clamp(x, 0.0, 0.96);
    return 1.0 - sqrt(1.0 - c * c * 0.92);
}

half4 main(float2 coord) {
    if (refractionHeight <= 0.001) {
        return content.eval(coord);
    }
    float2 p = coord - center;
    float sd = sdRing(p, ringRadius, halfThickness);

    // Coverage, feathered over a unit either side of the edge. Everything below is
    // premultiplied, so scaling the colour by this scales its alpha with it.
    float aa = 1.0 - smoothstep(-1.0, 1.0, sd);
    if (aa <= 0.0) {
        return half4(0.0);
    }

    // Deep enough inside the band that the lens has nothing left to do.
    half4 color;
    if (-sd >= refractionHeight) {
        color = content.eval(coord) * aa;
    } else {
        float d = circleMap(1.0 - -min(sd, 0.0) / refractionHeight) * refractionAmount;
        float2 grad = gradSdRing(p, ringRadius);
        color = content.eval(coord + d * grad) * aa;
    }
    // Unified opaqueness synced identically with panes and SDF glass typography.
    float opq = clamp(opaqueness, 0.0, 1.0);
    if (opq > 0.002) {
        float edgeFrac = clamp(1.0 - (-min(sd, 0.0) / max(refractionHeight, 0.001)), 0.0, 1.0);
        float bevelKeep = 1.0 - 0.22 * edgeFrac * (1.0 - opq);
        color.rgb = mix(color.rgb, opaqueColor.rgb * aa, half(opq * bevelKeep));
    }
    // The backdrop's own tint, for a band with none of its own — the same thing the
    // buttons get, and for the same reason: clear glass has nothing to show over black.
    // Premultiplied by coverage, like everything else here.
    color.rgb = mix(color.rgb, tint.rgb * aa, tint.a);
    return color;
}"""

    /**
     * Type made of glass, bent through a distance field rather than a rounded rectangle.
     *
     * The reference's own SdfShader, and the one effect here that cannot work off a shape
     * this file knows how to describe. Every other pane is a rounded rectangle and gets
     * its distance field from arithmetic; letterforms have no closed form, so the field is
     * measured into a texture beforehand — see SdfText — and this reads it back.
     *
     * The texture's channels: red is the signed distance about a half, green and blue are
     * the surface normal on the same mapping, alpha is the glyph's own coverage. That last
     * one is what keeps this from drawing a rectangle of bent light: everything outside a
     * letter returns nothing at all.
     */
    private val SDF_TEXT = """
uniform shader content;
uniform shader sdfTex;

uniform float2 size;
uniform float2 sdfTexSize;
uniform float rasterScale;
uniform float refractionHeight;
uniform float lightAngle;
uniform float chromaticAberration;
uniform float outlineStrength;
layout(color) uniform half4 outlineColor;
layout(color) uniform half4 tint;
uniform float opaqueness;
layout(color) uniform half4 opaqueColor;

float circleMap(float x) {
    float c = clamp(x, 0.0, 0.96);
    return 1.0 - sqrt(1.0 - c * c * 0.92);
}

half4 main(float2 coord) {
    float2 p = coord / size * sdfTexSize;
    if (p.x < 0.0 || p.y < 0.0 || p.x >= sdfTexSize.x || p.y >= sdfTexSize.y) {
        return half4(0.0);
    }
    half4 v = sdfTex.eval(p);
    float alpha = clamp(float(v.a), 0.0, 1.0);
    if (alpha <= 0.003) {
        return half4(0.0);
    }
    float sd = float(v.r) * 2.0 - 1.0;

    // Smooth bilinear normal over the supersampled distance field (eliminates facet jitter).
    float stepTex = max(1.0, sdfTexSize.x / max(size.x / rasterScale, 1.0) * 0.65);
    float2 n0 = float2(v.gb) * 2.0 - 1.0;
    float2 n1 = float2(sdfTex.eval(p + float2(stepTex, 0.0)).gb) * 2.0 - 1.0;
    float2 n2 = float2(sdfTex.eval(p - float2(stepTex, 0.0)).gb) * 2.0 - 1.0;
    float2 n3 = float2(sdfTex.eval(p + float2(0.0, stepTex)).gb) * 2.0 - 1.0;
    float2 n4 = float2(sdfTex.eval(p - float2(0.0, stepTex)).gb) * 2.0 - 1.0;
    float2 nSum = n0 * 2.0 + n1 + n2 + n3 + n4;
    float2 normal = length(nSum) > 0.001 ? normalize(nSum) : float2(0.0, -1.0);

    // Smooth domed crystal profile: smoothly bends near curved shoulders, crystal clear inside.
    float depth = clamp(-sd, 0.0, 1.0);
    float edgeFactor = 1.0 - smoothstep(0.0, 0.88, depth);
    float curve = refractionHeight > 0.001 ? circleMap(edgeFactor * 0.92) : 0.0;
    float2 shift = curve * refractionHeight * normal;
    float2 refractedCoord = coord - shift;

    half4 color;
    if (chromaticAberration > 0.02 && refractionHeight > 0.001) {
        float2 disp = shift * (chromaticAberration * 0.24);
        half4 rTap = content.eval(refractedCoord + disp);
        half4 yTap = content.eval(refractedCoord + disp * 0.5);
        half4 gTap = content.eval(refractedCoord);
        half4 cTap = content.eval(refractedCoord - disp * 0.5);
        half4 bTap = content.eval(refractedCoord - disp);
        color = half4(
            rTap.r * 0.55 + yTap.r * 0.45,
            yTap.g * 0.25 + gTap.g * 0.50 + cTap.g * 0.25,
            cTap.b * 0.45 + bTap.b * 0.55,
            gTap.a
        );
    } else {
        color = content.eval(refractedCoord);
    }

    // Transmissive glass tinting: preserves refracted light & depth through the tinted body.
    half lum = dot(color.rgb, half3(0.299, 0.587, 0.114));
    half3 transmitted = color.rgb * mix(half3(1.0), tint.rgb, half(0.65));
    half3 litTint = tint.rgb * clamp(half(0.48) + half(0.72) * lum, half(0.0), half(1.28));
    half3 glassBody = mix(transmitted, litTint, half(0.55));
    color.rgb = mix(color.rgb, glassBody, tint.a);

    // Unified opaqueness synced identically with Control Center, Notifications, and all glass panes.
    float opq = clamp(opaqueness, 0.0, 1.0);
    if (opq > 0.002) {
        float bevelKeep = 1.0 - 0.22 * edgeFactor * (1.0 - opq);
        color.rgb = mix(color.rgb, opaqueColor.rgb, half(opq * bevelKeep));
    }

    // Realistic physical glass specular & subtle depth shading ON TOP of opaqueness (NO flat outline).
    float specTop = pow(clamp(dot(normal, float2(-0.45, -0.89)), 0.0, 1.0), 2.4);
    float specBot = pow(clamp(dot(normal, float2(0.45, 0.89)), 0.0, 1.0), 3.2) * 0.42;
    float shoulder = smoothstep(0.18, 0.86, edgeFactor) * smoothstep(0.0, 0.55, alpha);
    float outScale = clamp(outlineStrength, 0.0, 2.0);
    color.rgb *= 1.0 - 0.11 * shoulder * (1.0 - specTop) + 0.14 * specTop * shoulder * outScale;
    float specGlint = (0.20 * specTop + 0.09 * specBot + 0.025 * shoulder) * shoulder * outScale;
    color.rgb += outlineColor.rgb * half(specGlint);

    return half4(color.rgb * half(alpha), half(alpha));
}"""

    /**
     * A body of liquid, which is a lens whatever it is sitting in.
     *
     * NOT AN EDGE EFFECT, which is what makes it a different shader rather than another
     * setting on the refraction one. That shader bends a band around a pane's border and
     * hands the middle straight through, because that is what a sheet of glass does. A
     * VOLUME of something does the opposite: the middle is where the most of it is, so
     * the middle is where it magnifies most, and there is no border to bend at — the
     * meniscus is a real boundary and wants a hard edge, not a gradient.
     *
     * So: sample toward the centre. Every coordinate is pulled in by the zoom, which
     * spreads what was behind the middle of the glass across the whole of it. There is no
     * risk of sampling outside the source, either, because pulling coordinates INWARD
     * from a rectangle can only ever land inside it.
     */
    private val MAGNIFIER = """
uniform shader content;

uniform float2 size;
uniform float zoom;

half4 main(float2 coord) {
    float2 mid = size * 0.5;
    return content.eval(mid + (coord - mid) / zoom);
}"""

    /**
     * Compiled once and reused.
     *
     * A RuntimeShader is a compile; doing it per frame per pane would put a shader
     * compiler on the draw path of an always-on display. Uniforms are set per use, which
     * is cheap, so one instance of each serves every pane.
     */
    val ringLens: RuntimeShader by lazy { RuntimeShader(RING_LENS) }
    val sdf: RuntimeShader by lazy { RuntimeShader(SDF_TEXT) }
    val magnifier: RuntimeShader by lazy { RuntimeShader(MAGNIFIER) }
    val refraction: RuntimeShader by lazy { RuntimeShader(REFRACTION) }
    /** A refraction of its own, for a RenderEffect: an effect snapshots its uniforms, so it must not share. */
    fun newRefraction(): RuntimeShader = RuntimeShader(REFRACTION)
    val dispersion: RuntimeShader by lazy { RuntimeShader(DISPERSION) }
    val highlight: RuntimeShader by lazy { RuntimeShader(HIGHLIGHT) }
    val ambient: RuntimeShader by lazy { RuntimeShader(AMBIENT) }

    // -- the numbers, in one place ----------------------------------------------------

    // -- the lens, at the example's own numbers ---------------------------------------
    //
    // Taken from the reference rather than tuned by eye, and the two components it draws
    // these from agree closely enough to be one set. Its slider thumb, PRESSED, is
    // lens(10dp, 14dp, chromaticAberration = true) on a 40x24dp thumb — 42% and 58% of
    // its short side. Its tab bar's container is lens(24dp, 24dp). So: the same fractions
    // for everything, capped where a container would otherwise take more than the
    // reference gives one.

    /**
     * How much the charging cell's liquid magnifies what is behind it.
     *
     * Small. A quarter again is enough for the readout to visibly step as it crosses the
     * meniscus, which is the whole tell — the eye reads "there is something in there"
     * from the discontinuity at the surface rather than from the magnification itself.
     * Push it further and the cell stops being a glass of liquid and starts being a
     * porthole with a different picture in it.
     */
    /**
     * How far the charge figure bends what is behind it, in panel units.
     *
     * Larger than a pane's, and it has to be: a pane bends a band around its edge and the
     * eye reads the whole rectangle as glass, where a letterform is nearly ALL edge. Bent
     * as gently as a card it reads as slightly smudged type rather than as glass.
     */
    const val SDF_REFRACTION = 22f

    /** Where the light is, for the bevel. The same 45 degrees everything else here uses. */
    const val SDF_LIGHT_ANGLE = 45f

    /**
     * How much of the figure is its colour, lit by what the glass bends (see the shader).
     *
     * Most of it. At 0.40 of a flat wash the colour was lost over a dark panel; lit from
     * within, the glass's light and dark, its bevel and what it bends still show at this
     * weight, so it reads as glass in its real colour rather than as coloured type.
     */
    const val SDF_TINT = 0.78f

    /**
     * How thick the glass ring's band is, against the reading's own stroke.
     *
     * Wider than the colour it holds, because it is a vessel for it — a band the same
     * width as its contents reads as a coloured ring that happens to be shiny, where one
     * the reading sits inside reads as glass with something in it.
     */
    const val RING_BAND = 1.7f

    /** And how much slimmer the reading gets, now that it is inside something. */
    const val RING_FILL = 0.70f

    /**
     * The lit edges of a glass ring, and how bright they are.
     *
     * Every other pane here gets a rim from the reference's highlight shader, which is
     * built around a rounded rectangle. A ring has two edges rather than four and both are
     * circles, so they are simply stroked — and they matter more here than anywhere else:
     * without them the band is a distortion in the panel rather than an object lying on
     * it, because a lens with no edge has nowhere to start.
     */
    const val RING_RIM_ALPHA = 0x3A
    const val RING_RIM_WIDTH = 1.1f

    const val LIQUID_ZOOM = 1.25f

    /** How deep into a pane the bending reaches, as a fraction of its short side. */
    const val HEIGHT = 0.42f

    /** And no deeper than the reference's container lens, in panel units. */
    const val HEIGHT_MAX = 21f

    /** How far the backdrop is displaced at the edge, likewise as a fraction. */
    const val AMOUNT = 0.58f

    /** And no further than the same. */
    const val AMOUNT_MAX = 21f

    /**
     * How much the edges split into colour.
     *
     * One, which is what `chromaticAberration = true` sets. It was 0.7 for a while on the
     * reasoning that full aberration might read as a fault on a large pane; the reference
     * does not think so, and it is the one that has been looked at.
     */
    const val ABERRATION = 1f

    /**
     * How hard a BUTTON splits light: not at all.
     *
     * Not a second opinion about the material — the reason a bar and a card share one
     * figure still holds. It is about what is behind them. A button sits over the record,
     * which is the highest-contrast thing on this panel, and dispersion is only ever as
     * visible as the edge it is splitting: what reads as a bevel over flat colour reads
     * as a rainbow over a black-and-white sleeve. Came down from 1 through 0.65 and 0.3
     * on the way to finding that out.
     *
     * Zero also costs less than a small number. The dispersion shader takes seven samples
     * of the backdrop to build one pixel, and at zero they all land in the same place —
     * so a button asks for the plain lens instead, which takes one. See drawGlassPane.
     */
    const val BUTTON_ABERRATION = 0f

    /**
     * How much the bend follows the pane's centre rather than its nearest edge.
     *
     * ZERO, because the reference's `depthEffect` defaults to false and neither the
     * slider nor the tab bar turns it on. It was 0.28 here on the theory that a long thin
     * pane needs help not to look like two curved ends with a flat strip between them —
     * which is a real effect, and not one the component this is modelled on accepts.
     */
    const val DEPTH = 0f

    /**
     * Where the light comes from, in radians.
     *
     * Forty-five degrees, which is what both of the reference's highlight styles use.
     */
    const val LIGHT_ANGLE = 0.7853982f

    /** How tightly the rim gathers. One, again the reference's own. */
    const val LIGHT_FALLOFF = 1f

    /** The flat rim's colour: Highlight.Default is white at a half. */
    const val LIGHT_COLOR = 0x80FFFFFF.toInt()

    /**
     * How thick a rim is drawn, in panel units.
     *
     * The reference's Highlight is 0.5dp and its thumb takes two thirds of that. Both are
     * hairlines; at this panel's scale that is about one unit.
     */
    const val RIM_WIDTH = 1.4f

    /** A thumb's rim, thinner again — the reference divides its width by one and a half. */
    const val THUMB_RIM_WIDTH = 0.9f

    /**
     * The pane's own tint, over the refracted backdrop.
     *
     * Glass is not clear, and on a panel that is largely black a wholly clear pane is an
     * invisible one. This is what gives a notification a body to read text against.
     */
    const val TINT = 0x26FFFFFF

    // NO BLUR CONSTANT, and that is deliberate rather than an omission. The glass here is
    // clear: what is behind a pane is bent, never softened. A blur is what a surface does
    // when you cannot see through it, and being able to see through it is the point.

    /**
     * The tint behind a pressable glyph: none, the same as a thumb's.
     *
     * A button and a held thumb are the same object here — a small piece of glass with
     * something on it — so they are made of the same nothing.
     */
    /**
     * An account card's body.
     *
     * Lighter than a notification's. A card that arrives, says something and leaves can
     * afford to be a surface you read type against; these two are on the panel the whole
     * time, behind the readings themselves, and at a notice's weight they turn the whole
     * middle of the display milky.
     */
    const val CARD_TINT = 0x14FFFFFF

    const val DISC_TINT = 0x00000000

    /**
     * How much of a bar or a ring's own colour survives once it is glass.
     *
     * A reading has to stay readable. Glass that took the accent down to a whisper would
     * be a panel that looked better and told you less, which is the wrong trade for the
     * one thing on here that is actually information.
     */
    const val READING_ALPHA = 0xD8

    /** How wide the sheen along a ring's outer edge is drawn, in panel units. */
    const val SHEEN_WIDTH = 3f

    /**
     * A thumb's body: NONE.
     *
     * This is the reference's pressed state, and it is emphatic about it — the thumb's
     * surface is drawn as `White.copy(alpha = 1 - pressProgress)`, so a thumb at rest is
     * solid white and a thumb held is not tinted at all. Pressed, it is purely a lens
     * with a rim: what you see through it IS the thumb.
     *
     * Which is also why the tint that was here read wrong. A white body at 55% turns the
     * lens into a frosted lozenge — the one thing the reference stops doing the moment
     * you touch it.
     */
    const val THUMB_TINT = 0x00000000

    /**
     * How present the ambient rim is. The reference's Highlight.Ambient intensity.
     *
     * Thumbs wear the ambient rim — lit on one side, shaded on the other, no colour of
     * its own — where the larger panes take the flat white edge. That is the difference
     * between a bevelled object and a sheet of glass, and a thumb is an object.
     */
    const val AMBIENT_ALPHA = 0.38f

    /**
     * The charging cell's own body.
     *
     * Fainter than a card's, because this pane has something in it. A tint heavy enough
     * to read type against would also be heavy enough to mute the liquid, and the liquid
     * is the whole of what the cell is for.
     */
    const val CHARGE_TINT = 0x1AFFFFFF

}
