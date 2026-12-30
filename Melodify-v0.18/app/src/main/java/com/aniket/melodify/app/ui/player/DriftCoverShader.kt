package com.aniket.melodify.app.ui.player

/**
 * Android AGSL adaptation of Drift Studio's dual-phase WebGL sampling.
 * Copyright (c) 2026 Doug Alder. MIT, see assets/loop-models/LICENSE-Drift-Studio.txt.
 * Upstream dougalder/drift-studio a30e7e32361287a303d218b15e655ced443cf12b.
 * The atlas encodes strength, material and local direction. Locked areas use zero strength.
 */
internal const val DRIFT_COVER_SHADER = """
    uniform shader cover;
    uniform shader regions;
    uniform float2 extent;
    uniform float2 atlas;
    uniform float time;

    half4 driftSample(float2 uv, float2 delta, half4 mask, half4 base) {
        float2 q = uv + delta;
        half4 endMask = regions.eval(q * atlas);
        half4 midMask = regions.eval((uv + 0.5 * delta) * atlas);
        if (abs(float(endMask.g) - float(mask.g)) > 0.09 ||
            abs(float(midMask.g) - float(mask.g)) > 0.09) return base;
        float opacity = smoothstep(0.02, 0.28, min(float(endMask.r), float(midMask.r)));
        return mix(base, cover.eval(q * extent), half(opacity));
    }

    half4 main(float2 p) {
        float2 uv = p / extent;
        half4 base = cover.eval(p);
        half4 m = regions.eval(uv * atlas);
        if (m.r < 0.015) return base;
        float family = floor(float(m.g) * 5.0 + 0.5);
        float power = float(m.r);
        float bend = (float(m.b) - 0.5) * 2.0;
        float a = time * 6.283185307;
        float wave = sin(a + uv.y * 11.0 + uv.x * 3.0);
        float2 flow = float2(0.0);
        float2 sway = float2(0.0);
        float cycles = 1.0;
        float light = 0.0;
        if (family == 1.0) {
            float wind = sin(a * 2.0 + uv.y * 8.0 + bend) + 0.32 * wave;
            sway = float2(wind * 0.021, wind * bend * 0.008);
            light = 0.045 * wind;
        } else if (family == 2.0) {
            float fold = sin(a + uv.x * 12.0 + bend + 6.0 * uv.y);
            sway = float2(0.012 * fold, 0.015 * wave);
            light = 0.08 * fold;
        } else if (family == 3.0) {
            float ripple = sin(3.0*a + uv.y*96.0 + 7.0*uv.x + bend);
            flow = float2(0.068, 0.014*bend);
            sway = float2(0.005*wave, 0.007*ripple);
            cycles = 3.0;
            light = 0.12*ripple + 0.04*wave;
        } else if (family == 4.0) {
            flow = float2(0.105, 0.031*bend - 0.018);
            sway = float2(0.0, 0.009*wave);
            cycles = 2.0;
            light = 0.08*wave;
        } else {
            float sheen = max(0.0, cos(a - uv.x*5.0 - uv.y*2.0 + bend));
            light = 0.42*sheen*sheen*sheen - 0.06;
        }
        float u = fract(time * cycles);
        float v = fract(u + 0.5);
        float blendWeight = 1.0 - abs(2.0*u - 1.0);
        half4 color = base;
        if (family == 3.0 || family == 4.0) {
            half4 first = driftSample(uv, power*(sway-flow*(u-0.5)), m, base);
            half4 second = driftSample(uv, power*(sway-flow*(v-0.5)), m, base);
            color = mix(second, first, half(blendWeight));
        } else if (family != 5.0) {
            color = driftSample(uv, power*sway, m, base);
        }
        color.rgb *= half(1.0 + power*light);
        return color;
    }
"""
