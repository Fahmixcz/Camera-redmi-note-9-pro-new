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

void main() {
    vec3 source = texture(uTexture, vUv).rgb;
    vec3 result = clamp(grade(source), 0.0, 1.0);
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
