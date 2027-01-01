package com.newrearui.launcher.ui

import android.graphics.RuntimeShader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.ui.graphics.Color

/**
 * Clean-room GPU AGSL shader rendering a 3D smoky obsidian glass sphere wrapped by a calm,
 * orbiting 3D ring with 4 distinct progressively-fading trails. Both the leading ring and
 * all 4 trails physically unfold all the way to the 360-degree perimeter edge circle with
 * matched brightness so settling into the static ring has zero dip, gap, or pop.
 */
internal object StatusOrbShader {

    private const val SRC = """
uniform float2 iResolution;
uniform float uPhase;
uniform float uTrail;
uniform float uSettle;
uniform float uDark;
uniform float3 uAccent;
uniform float3 uBright;

const float PI = 3.14159265;
const float TWO_PI = 6.28318530;

// Smooth 3D ring orientation for normalized ring progress u in [0, 1].
// At u <= 0 and u >= 1, returns (0, 0, 1) — the exact full 360-degree outer perimeter circle!
float3 ringNormal(float u) {
    float uc = clamp(u, 0.0, 1.0);
    // Smooth tip into 3D sweep and long, graceful deceleration out to the outer edge at uc = 1.0.
    float env = smoothstep(0.0, 0.14, uc) * smoothstep(1.0, 0.56, uc);
    float beta = env * (0.46 * PI + 0.10 * PI * sin(2.0 * PI * uc - 0.2));
    // Calm orbital sweep (~250 deg) so the 4 trails fan distinctly behind the lead ring.
    float az = TWO_PI * 0.70 * uc + 0.12 * sin(TWO_PI * uc);
    float sb = sin(beta);
    float cb = cos(beta);
    return float3(sb * sin(az), sb * cos(az), cb);
}

float ellipseDistSq(float ex, float py, float a, float b, float t) {
    float dx = ex - a * cos(t);
    float dy = py - b * sin(t);
    return dx * dx + dy * dy;
}

// Sub-pixel exact 2D distance from (ex, ey) to one hemisphere of a tilted 3D ring of radius R.
// Returns float3(dist2D, depthAbs, angleT).
float3 halfEllipseDist(float ex, float ey, float R, float nz, float sb, float hemiSign) {
    float yCoeff = (hemiSign < 0.0) ? -nz : nz;
    float a = R;
    float b = R * abs(yCoeff);
    float py = (yCoeff >= 0.0) ? ey : -ey;

    if (b < 0.003 * a) {
        float c = clamp(ex / a, -1.0, 1.0);
        float s = sqrt(max(0.0, 1.0 - c * c));
        float dx = ex - a * c;
        float dy = py;
        return float3(sqrt(dx * dx + dy * dy), sb * s, acos(c));
    }

    float t1 = clamp(atan(max(py, 0.0001) / b, ex / a), 0.0, PI);
    float t2 = acos(clamp(ex / a, -1.0, 1.0));
    float t = (ellipseDistSq(ex, py, a, b, t1) <= ellipseDistSq(ex, py, a, b, t2)) ? t1 : t2;

    float b2a2 = b * b - a * a;
    for (int k = 0; k < 2; k++) {
        float s = sin(t);
        float c = cos(t);
        float g = b2a2 * s * c + a * ex * s - b * py * c;
        float gp = b2a2 * (c * c - s * s) + a * ex * c + b * py * s;
        if (gp > 0.0005) {
            t = clamp(t - g / gp, 0.0, PI);
        }
    }

    float sFinal = sin(t);
    float cFinal = cos(t);
    float dx = ex - a * cFinal;
    float dy = py - b * sFinal;
    return float3(sqrt(dx * dx + dy * dy), sb * sFinal, t);
}

half4 main(float2 fragCoord) {
    float2 center = iResolution * 0.5;
    float R = min(iResolution.x, iResolution.y) * 0.415;
    float2 p = (fragCoord - center) / R;
    float r = length(p);

    if (r > 1.28) {
        return half4(0.0);
    }

    float darkMode = uDark;
    float rRing = 0.980;
    float rSphere = 0.935;
    float leadArrived = smoothstep(0.92, 1.0, clamp(uPhase, 0.0, 1.0));
    float haloLevel = max(uSettle, leadArrived);

    float3 backAccum = float3(0.0);
    float backAlpha = 0.0;
    float3 frontAccum = float3(0.0);
    float frontAlpha = 0.0;
    float scatterAccum = 0.0;

    // Lead ring + 4 trailing rings stay visible until trail #4 has also reached u = 1.0.
    float trailGain = smoothstep(0.0, 0.010, uTrail);
    if (r <= 1.22 && uSettle < 0.999) {
        for (int i = 0; i < 5; i++) {
            float fi = float(i);
            float sampleU = clamp(uPhase - fi * uTrail, 0.0, 1.0);
            float3 n = ringNormal(sampleU);
            float xyLen = length(n.xy);
            float2 minorAxis = (xyLen > 0.0005) ? (n.xy / xyLen) : float2(0.0, 1.0);
            float2 majorAxis = float2(-minorAxis.y, minorAxis.x);
            float ex = dot(p, majorAxis);
            float ey = dot(p, minorAxis);
            float sb = sqrt(max(0.0, 1.0 - n.z * n.z));

            // Lead ring stays crisp at full perimeter brightness until uSettle takes over;
            // trails 1..4 glide all the way out to sampleU = 1.0 before merging into the outer ring.
            float trailMerge = 1.0 - smoothstep(0.985, 1.0, sampleU);
            float weight = (1.0 - uSettle);
            float coreW = 0.031;
            float glowW = 0.050;
            if (i == 1) {
                weight = 0.62 * trailGain * trailMerge * (1.0 - uSettle);
                coreW = 0.027;
                glowW = 0.062;
            } else if (i == 2) {
                weight = 0.38 * trailGain * trailMerge * (1.0 - uSettle);
                coreW = 0.024;
                glowW = 0.074;
            } else if (i == 3) {
                weight = 0.21 * trailGain * trailMerge * (1.0 - uSettle);
                coreW = 0.022;
                glowW = 0.086;
            } else if (i == 4) {
                weight = 0.10 * trailGain * trailMerge * (1.0 - uSettle);
                coreW = 0.020;
                glowW = 0.098;
            }

            if (weight > 0.001) {
                float isLead = (i == 0) ? 1.0 : 0.0;
                // Smoothly lifts back-half luminance to full settled circle brightness as ring opens flat (sb -> 0).
                float edgeFactor = 1.0 - smoothstep(0.02, 0.28, sb);
                float lumaMod = 0.92 + 0.12 * abs(p.y / max(r, 0.001));

                float3 backInfo = halfEllipseDist(ex, ey, rRing, n.z, sb, 1.0);
                float bCore = 1.0 - smoothstep(coreW * 0.50, coreW, backInfo.x);
                float bGlow = exp(-backInfo.x / glowW);
                float bStrength = (bCore * mix(0.94, 1.08, edgeFactor) + bGlow * mix(0.32, 0.24, edgeFactor)) * weight;
                float3 bEdgeCol = mix(uAccent * lumaMod, uBright, bCore * 0.36);
                float3 bTiltCol = mix(uAccent * 0.76, uBright * 0.96, isLead * bCore * 0.30);
                float3 bCol = mix(bTiltCol, bEdgeCol, edgeFactor);
                backAccum += bCol * bStrength;
                backAlpha = max(backAlpha, clamp(bStrength * (isLead > 0.5 ? 1.15 : 0.90), 0.0, 1.0));

                float3 frontInfo = halfEllipseDist(ex, ey, rRing, n.z, sb, -1.0);
                float fCore = 1.0 - smoothstep(coreW * 0.50, coreW, frontInfo.x);
                float fGlow = exp(-frontInfo.x / glowW);
                float fStrength = (fCore * (isLead > 0.5 ? 1.08 : 0.92) + fGlow * mix(0.32, 0.24, edgeFactor)) * weight;
                float depthShade = 0.90 + 0.14 * frontInfo.y + 0.04 * (-p.y);
                float3 fTiltCol = mix(uAccent * depthShade, uBright * (0.96 + 0.05 * frontInfo.y), clamp(fCore * (isLead > 0.5 ? 0.38 : 0.22), 0.0, 1.0));
                float3 fEdgeCol = mix(uAccent * lumaMod, uBright, fCore * 0.36);
                float3 fCol = mix(fTiltCol, fEdgeCol, edgeFactor);
                frontAccum += fCol * fStrength;
                frontAlpha = max(frontAlpha, clamp(fStrength * (isLead > 0.5 ? 1.15 : 0.90), 0.0, 1.0));

                scatterAccum += fGlow * weight * 0.24 * (1.0 - edgeFactor);
            }
        }

        // Preserve full un-damped color once the ring opens out to the edge (zero brightness dip!).
        float comp = 0.24 * (1.0 - leadArrived);
        backAccum = backAccum / (1.0 + backAccum * comp);
        frontAccum = frontAccum / (1.0 + frontAccum * comp);
        backAlpha = clamp(backAlpha, 0.0, 1.0);
        frontAlpha = clamp(frontAlpha, 0.0, 1.0);
    }

    // 2. Soft ambient outer halo behind the orb (ramps seamlessly once lead ring reaches perimeter).
    float haloDist = abs(r - rRing);
    float outerBloom = exp(-haloDist * 10.5) * (0.16 + 0.22 * haloLevel) * smoothstep(1.26, 0.95, r);
    float3 col = uAccent * outerBloom * (darkMode > 0.5 ? 1.0 : 0.60);
    float alpha = outerBloom * (darkMode > 0.5 ? 0.84 : 0.50);

    // Composite back-half rings behind the smoky sphere (when tilted inside rSphere) and cleanly on the rim (when outside rSphere).
    col = col * (1.0 - backAlpha) + backAccum * backAlpha;
    alpha = clamp(alpha + backAlpha * (1.0 - alpha), 0.0, 1.0);

    // 3. Translucent smoky 3D obsidian glass sphere (radius 0.935 -> never hides the 0.980 outer ring!).
    if (r <= rSphere + 0.016) {
        float sMask = 1.0 - smoothstep(rSphere - 0.014, rSphere + 0.014, r);
        float rc = min(r, rSphere);
        float zS = sqrt(max(0.0, rSphere * rSphere - rc * rc));
        float3 nS = float3(p.x, p.y, zS) / rSphere;

        float oneMinusNz = max(0.0, 1.0 - nS.z);
        float fresnel = oneMinusNz * oneMinusNz * sqrt(max(oneMinusNz, 0.0001));
        float topSheen = 0.52 + 0.48 * clamp(-nS.y * 0.90 - nS.x * 0.25 + 0.28, 0.0, 1.0);
        float ndl = max(0.0, dot(nS, normalize(float3(-0.32, -0.60, 0.73))));
        float ndl2 = ndl * ndl;
        float softSpec = ndl2 * ndl2;

        float3 baseDark = darkMode > 0.5
            ? float3(0.022, 0.022, 0.026)
            : float3(0.93, 0.94, 0.96);
        float3 rimLight = darkMode > 0.5
            ? float3(0.28, 0.27, 0.28) * fresnel * topSheen + float3(0.10, 0.095, 0.095) * softSpec
            : float3(-0.07, -0.06, -0.05) * fresnel;

        float rr = clamp(r / rSphere, 0.0, 1.0);
        float rr2 = rr * rr;
        float innerRingGlow = (rr2 * rr2) * (0.20 + 0.26 * haloLevel);
        float3 bounceGlow = uAccent * (clamp(scatterAccum, 0.0, 1.1) * 0.30 * (1.0 - haloLevel) + innerRingGlow);

        float3 sphereCol = max(float3(0.0), baseDark + rimLight + bounceGlow);
        float sphereOpacity = (darkMode > 0.5 ? (0.82 + 0.11 * fresnel) : 0.92) * sMask;

        col = col * (1.0 - sphereOpacity) + sphereCol * sphereOpacity;
        alpha = clamp(alpha + sphereOpacity * (1.0 - alpha), 0.0, 1.0);
    }

    // 4. Composite front-half rings + 4 trails IN FRONT OF the glass sphere.
    col = col * (1.0 - frontAlpha) + frontAccum * frontAlpha;
    alpha = clamp(alpha + frontAlpha * (1.0 - alpha), 0.0, 1.0);

    // 5. Final crisp perimeter ring + inner aura once lead ring + trails have arrived at the outer edge!
    float ringFadeIn = max(uSettle, leadArrived * 0.85);
    if (ringFadeIn > 0.002) {
        float ringHalfW = 0.031;
        float dRing = abs(r - rRing);

        float innerAura = exp(-dRing * 14.5) * 0.44 * haloLevel;
        float auraAlpha = clamp(innerAura * (darkMode > 0.5 ? 0.92 : 0.52), 0.0, 1.0);
        col = col + uAccent * auraAlpha * 0.52;
        alpha = clamp(alpha + auraAlpha * (1.0 - alpha), 0.0, 1.0);

        if (uSettle > 0.002) {
            float ringCore = 1.0 - smoothstep(ringHalfW * 0.50, ringHalfW, dRing);
            float lumaMod = 0.92 + 0.12 * abs(p.y / max(r, 0.001));
            float3 ringCol = mix(uAccent * lumaMod, uBright, ringCore * 0.36);

            float coreAlpha = clamp(ringCore * uSettle, 0.0, 1.0);
            col = col * (1.0 - coreAlpha) + ringCol * coreAlpha;
            alpha = clamp(alpha + coreAlpha * (1.0 - alpha), 0.0, 1.0);
        }
    }

    col = clamp(col, 0.0, 1.0);
    alpha = clamp(alpha, 0.0, 1.0);
    return half4(col * alpha, alpha);
}
"""

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    fun create(): RuntimeShader = RuntimeShader(SRC)

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    fun update(
        shader: RuntimeShader,
        width: Float,
        height: Float,
        phase: Float,
        trail: Float,
        settle: Float,
        dark: Boolean,
        accent: Color,
        bright: Color,
    ) {
        shader.setFloatUniform("iResolution", width.coerceAtLeast(1f), height.coerceAtLeast(1f))
        shader.setFloatUniform("uPhase", phase)
        shader.setFloatUniform("uTrail", trail)
        shader.setFloatUniform("uSettle", settle)
        shader.setFloatUniform("uDark", if (dark) 1f else 0f)
        shader.setFloatUniform("uAccent", accent.red, accent.green, accent.blue)
        shader.setFloatUniform("uBright", bright.red, bright.green, bright.blue)
    }
}
