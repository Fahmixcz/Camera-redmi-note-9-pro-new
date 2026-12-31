package com.fhhmicam.app.gl

object Shaders {
    const val VERTEX = """#version 300 es
in vec2 aPosition;
uniform mat4 uTexMatrix;
out vec2 vUv;
void main() {
    gl_Position = vec4(aPosition, 0.0, 1.0);
    vUv = (uTexMatrix * vec4(aPosition * 0.5 + 0.5, 0.0, 1.0)).xy;
}
"""

    const val MESH_VERTEX = """#version 300 es
in vec2 aPosition;
in vec2 aUv;
uniform mat4 uTexMatrix;
out vec2 vUv;
void main() {
    gl_Position = vec4(aPosition, 0.0, 1.0);
    vUv = (uTexMatrix * vec4(aUv, 0.0, 1.0)).xy;
}
"""

    const val COPY = """#version 300 es
precision mediump float;
uniform sampler2D uTexture;
in vec2 vUv;
out vec4 color;
void main() {
    color = texture(uTexture, vUv);
}
"""

    const val EXTERNAL_COPY = """#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision mediump float;
uniform samplerExternalOES uTexture;
in vec2 vUv;
out vec4 color;
void main() {
    color = texture(uTexture, vUv);
}
"""

    const val BLUR = """#version 300 es
precision mediump float;
uniform sampler2D uTexture;
uniform vec2 uStep;
in vec2 vUv;
out vec4 color;
void main() {
    vec3 sum = texture(uTexture, vUv).rgb * 0.227;
    sum += (texture(uTexture, vUv + uStep).rgb + texture(uTexture, vUv - uStep).rgb) * 0.195;
    sum += (texture(uTexture, vUv + uStep * 2.0).rgb + texture(uTexture, vUv - uStep * 2.0).rgb) * 0.122;
    sum += (texture(uTexture, vUv + uStep * 3.0).rgb + texture(uTexture, vUv - uStep * 3.0).rgb) * 0.054;
    sum += (texture(uTexture, vUv + uStep * 4.0).rgb + texture(uTexture, vUv - uStep * 4.0).rgb) * 0.016;
    color = vec4(sum, 1.0);
}
"""

    /** Mixes the blurred copy back in outside the subject ellipse or tilt-shift band, and softens skin. */
    const val COMPOSE = """#version 300 es
precision mediump float;
uniform sampler2D uTexture;
uniform sampler2D uBlurred;
uniform bool uBand;
uniform bool uSmooth;
uniform vec2 uCenter;
uniform vec2 uRadius;
uniform vec2 uTexel;
in vec2 vUv;
out vec4 color;

bool skin(vec3 c) {
    float cb = 0.5 - 0.169 * c.r - 0.331 * c.g + 0.5 * c.b;
    float cr = 0.5 + 0.5 * c.r - 0.419 * c.g - 0.081 * c.b;
    return cb > 0.30 && cb < 0.50 && cr > 0.52 && cr < 0.68;
}

void main() {
    vec3 sharp = texture(uTexture, vUv).rgb;
    if (uSmooth && skin(sharp)) {
        vec3 sum = sharp;
        float weights = 1.0;
        for (int x = -2; x <= 2; x++) {
            for (int y = -2; y <= 2; y++) {
                vec3 s = texture(uTexture, vUv + vec2(x, y) * uTexel).rgb;
                // Neighbours across an edge barely count, so eyes and hair stay crisp.
                float w = exp(-dot(s - sharp, s - sharp) * 90.0);
                sum += s * w;
                weights += w;
            }
        }
        sharp = sum / weights;
    }
    vec2 offset = (vUv - uCenter) / uRadius;
    float mask = uBand ? smoothstep(1.0, 2.2, abs(offset.y)) : smoothstep(1.0, 1.6, length(offset));
    color = vec4(mix(sharp, texture(uBlurred, vUv).rgb, mask), 1.0);
}
"""

    /** Peaking and zebra read the ungraded signal so a colour profile cannot shift their thresholds. */
    const val GRADE = """#version 300 es
precision highp float;
uniform sampler2D uTexture;
uniform int uProfile;
uniform bool uPeaking;
uniform float uZebra;
uniform bool uFalseColor;
uniform float uTime;
uniform vec2 uTexel;
// Warmth, saturation, S-curve contrast, lifted blacks.
uniform vec4 uTone;
// Grain, vignette, highlight shoulder, clarity.
uniform vec4 uOptics;
uniform vec2 uGrain;
in vec2 vUv;
out vec4 color;

float luma(vec3 c) { return dot(c, vec3(0.2126, 0.7152, 0.0722)); }

vec3 grade(vec3 c) {
    float l = luma(c);
    if (uProfile == 1) return vec3((l - 0.5) * 1.35 + 0.5);
    if (uProfile == 2) {
        vec3 tint = mix(vec3(-0.03, 0.04, 0.07), vec3(0.08, 0.03, -0.06), smoothstep(0.2, 0.8, l));
        return (c - 0.5) * 1.08 + 0.5 + tint;
    }
    if (uProfile == 3) {
        vec3 d = mix(vec3(l), c, 0.75);
        return mix(d, d * d * (3.0 - 2.0 * d), 0.6) * vec3(1.03, 1.0, 0.95);
    }
    if (uProfile == 4) {
        vec3 lifted = log2(c * 7.0 + 1.0) / 3.0 * 0.82 + 0.08;
        return mix(vec3(luma(lifted)), lifted, 0.85);
    }
    if (uProfile == 5) return mix(c, c * c * (3.0 - 2.0 * c), 0.6);
    if (uProfile == 6) return mix(vec3(l), c, 1.35);
    if (uProfile == 7) return c * vec3(1.07, 1.01, 0.90);
    if (uProfile == 8) return c * vec3(0.92, 1.0, 1.08);
    return c;
}

vec3 look(vec3 c) {
    c = mix(vec3(luma(c)), c, uTone.y);
    c = mix(c, c * c * (3.0 - 2.0 * c), uTone.z);
    c *= vec3(1.0 + uTone.x, 1.0, 1.0 - uTone.x);
    c = uTone.w + c * (1.0 - uTone.w);
    vec3 over = max(c - 0.7, 0.0);
    c -= uOptics.z * over * over;
    c *= 1.0 - uOptics.y * smoothstep(0.45, 1.0, length(vUv - 0.5) * 1.414);
    // Fine luminance grain hides banding and keeps flat areas from looking plastic.
    float noise = fract(sin(dot(floor(vUv * uGrain), vec2(12.9898, 78.233)) + fract(uTime) * 43.0) * 43758.5453) - 0.5;
    return c + noise * uOptics.x * (1.0 - abs(luma(c) - 0.5));
}

vec3 exposureMap(float l) {
    if (l < 0.03) return vec3(0.35, 0.0, 0.5);
    if (l < 0.10) return vec3(0.0, 0.25, 0.9);
    if (l > 0.97) return vec3(0.9, 0.0, 0.0);
    if (l > 0.90) return vec3(1.0, 0.85, 0.0);
    if (l > 0.38 && l < 0.45) return vec3(0.1, 0.7, 0.2);
    if (l > 0.52 && l < 0.58) return vec3(1.0, 0.55, 0.65);
    return vec3(l);
}

float at(float x, float y) { return luma(texture(uTexture, vUv + vec2(x, y) * uTexel).rgb); }

// Sharpens one pixel wide and stays within the neighbours' range, so edges get crisp without halos.
vec3 clarify(vec3 c) {
    if (uOptics.w <= 0.0) return c;
    vec2 step = uTexel / 1.5;
    vec3 a = texture(uTexture, vUv + vec2(step.x, 0.0)).rgb;
    vec3 b = texture(uTexture, vUv - vec2(step.x, 0.0)).rgb;
    vec3 d = texture(uTexture, vUv + vec2(0.0, step.y)).rgb;
    vec3 e = texture(uTexture, vUv - vec2(0.0, step.y)).rgb;
    vec3 low = min(c, min(min(a, b), min(d, e)));
    vec3 high = max(c, max(max(a, b), max(d, e)));
    return clamp(c + uOptics.w * (4.0 * c - a - b - d - e), low, high);
}

void main() {
    vec3 source = texture(uTexture, vUv).rgb;
    vec3 result = clamp(look(clamp(grade(clarify(source)), 0.0, 1.0)), 0.0, 1.0);
    if (uPeaking) {
        float gx = at(1.0, -1.0) + 2.0 * at(1.0, 0.0) + at(1.0, 1.0)
                 - at(-1.0, -1.0) - 2.0 * at(-1.0, 0.0) - at(-1.0, 1.0);
        float gy = at(-1.0, 1.0) + 2.0 * at(0.0, 1.0) + at(1.0, 1.0)
                 - at(-1.0, -1.0) - 2.0 * at(0.0, -1.0) - at(1.0, -1.0);
        if (length(vec2(gx, gy)) > 0.45) result = vec3(0.85, 0.28, 0.05);
    }
    if (uZebra > 0.0 && luma(source) > uZebra && mod(gl_FragCoord.x + gl_FragCoord.y - uTime * 30.0, 16.0) < 8.0) {
        result = vec3(0.0);
    }
    if (uFalseColor) result = exposureMap(luma(source));
    color = vec4(result, 1.0);
}
"""
}
