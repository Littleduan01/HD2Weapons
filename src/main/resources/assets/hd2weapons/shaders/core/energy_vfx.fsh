#version 150

// EnergyParams: x=timeSec, y=intensity, z=mode, w=param
// Modes:
//   0 = Coherent Laser Beam / Plasma Trail Ribbon (u=0..1 across width, v=0..1 muzzle->impact, param: 0=plasma, 1=laser)
//   1 = In-Flight 3D Energy Orb (u=azimuth, v=latitude, param < 0.5 blue plasma orb, >= 0.5 golden laser orb)
//   2 = Impact Thermal Cut Flare / Blue Plasma Scorch Burst (param < 0.5 blue plasma, >= 0.5 golden laser)
//   3 = 3D Stretched Energy Sparks (v=0 white-hot tip -> 1 colored tail)
//   4 = Subtle Non-Bloomed Laser Vaporization Wisp
uniform vec4 EnergyParams;

in vec2 texCoord;
in vec4 vertexColor;
in float viewDist;

out vec4 fragColor;

const float TAU = 6.2831853;

float hash21(vec2 p) {
    p = fract(p * vec2(234.34, 435.345));
    p += dot(p, p + 34.23);
    return fract(p.x * p.y);
}

float noise2(vec2 p) {
    vec2 i = floor(p);
    vec2 f = fract(p);
    vec2 u = f * f * (3.0 - 2.0 * f);
    return mix(
        mix(hash21(i), hash21(i + vec2(1.0, 0.0)), u.x),
        mix(hash21(i + vec2(0.0, 1.0)), hash21(i + vec2(1.0, 1.0)), u.x),
        u.y
    );
}

float fbm(vec2 p) {
    float v = 0.0;
    float a = 0.5;
    mat2 rot = mat2(0.80, -0.60, 0.60, 0.80);
    for (int i = 0; i < 3; i++) {
        v += a * noise2(p);
        p = rot * p * 2.04 + vec2(11.3, 7.1);
        a *= 0.5;
    }
    return v;
}

float wrapFbm(float u, float v, float scaleU, float scaleV) {
    float ang = u * TAU;
    vec2 ring = vec2(cos(ang), sin(ang)) * scaleU;
    vec2 p1 = vec2(ring.x + v * 0.30, v * scaleV + ring.y);
    vec2 p2 = vec2(ring.y - v * 0.25, v * scaleV * 1.40 - ring.x);
    return 0.56 * fbm(p1) + 0.44 * fbm(p2);
}

void main() {
    float t = EnergyParams.x;
    float intensity = clamp(EnergyParams.y, 0.1, 3.0);
    float mode = EnergyParams.z;
    float param = EnergyParams.w;
    float alphaIn = vertexColor.a;
    if (alphaIn <= 0.002) discard;

    float distFade = clamp(1.0 - max(0.0, viewDist - 220.0) / 100.0, 0.0, 1.0);

    if (mode < 0.5) {
        // MODE 0: Coherent Laser Beam / Plasma Wake Ribbon
        float across = abs(texCoord.x * 2.0 - 1.0);
        float along = texCoord.y;
        float wave = 0.84 + 0.16 * sin(along * 26.0 - t * 44.0)
                   + 0.14 * (fbm(vec2(texCoord.x * 3.0, along * 8.0 - t * 28.0)) - 0.5);
        float core = exp(-across * across * 14.0);
        float sheath = exp(-across * 3.4) * wave;
        float endFade = smoothstep(0.0, 0.04, along) * (1.0 - smoothstep(0.96, 1.0, along) * 0.35);
        float tipBoost = 1.0 + 0.35 * smoothstep(0.84, 1.0, along);

        vec3 hotCore = param >= 0.5 ? vec3(1.00, 1.00, 0.88) : vec3(0.88, 0.97, 1.00);
        vec3 col = mix(vertexColor.rgb, hotCore, clamp(core * 0.92, 0.0, 1.0)) * intensity * tipBoost;
        float energy = clamp(core * 1.45 + sheath * 0.78, 0.0, 1.8) * endFade;
        float alpha = alphaIn * energy * distFade;
        if (alpha < 0.015) discard;
        fragColor = vec4(clamp(col, 0.0, 2.5), clamp(alpha, 0.0, 1.0));
        return;
    }

    if (mode < 1.5) {
        // MODE 1: In-Flight 3D Energy Orb (param < 0.5 blue plasma orb; >= 0.5 golden laser orb)
        float u = texCoord.x;
        float v = texCoord.y;
        float n1 = wrapFbm(u, v * 3.2 - t * 14.0, 1.9, 2.8);
        float n2 = wrapFbm(u + 0.37, v * 5.2 + t * 18.0, 2.8, 4.0);
        float arc = pow(clamp(1.0 - abs(n2 * 2.0 - 1.0), 0.0, 1.0), 3.8);
        float cells = smoothstep(0.18, 0.84, n1 * 0.70 + n2 * 0.35);

        vec3 deepCol  = param >= 0.5 ? vec3(1.00, 0.58, 0.04) : vec3(0.06, 0.28, 0.98);
        vec3 midCol   = param >= 0.5 ? vec3(1.00, 0.90, 0.16) : vec3(0.22, 0.68, 1.00);
        vec3 coreCol  = param >= 0.5 ? vec3(1.00, 1.00, 0.86) : vec3(0.86, 0.97, 1.00);
        vec3 col = mix(deepCol, midCol, clamp(cells * 1.15, 0.0, 1.0));
        col = mix(col, vertexColor.rgb, 0.35);
        col = mix(col, coreCol, clamp(arc * 0.85 + cells * 0.25, 0.0, 1.0)) * intensity;
        float alpha = alphaIn * clamp(0.55 + cells * 0.38 + arc * 0.65, 0.0, 1.0) * distFade;
        if (alpha < 0.015) discard;
        fragColor = vec4(clamp(col, 0.0, 2.5), clamp(alpha, 0.0, 1.0));
        return;
    }

    if (mode < 2.5) {
        // MODE 2: Impact Thermal Laser Burn Flare / Electric Blue Plasma Scorch Flash
        vec2 c = texCoord * 2.0 - 1.0;
        float r = length(c);
        if (r > 1.0) discard;
        float ang = atan(c.y, c.x);
        float n = fbm(c * 4.8 + vec2(t * 3.2, -t * 2.8));
        float spikes = 0.58 + 0.42 * pow(abs(cos(ang * 4.0 + t * 5.0)), 4.0)
                     + 0.32 * pow(abs(sin(ang * 7.0 - t * 8.0)), 6.0);
        float core = exp(-r * r * 11.5);
        float corona = exp(-r * 3.6) * spikes * (0.68 + 0.48 * n);
        float energy = clamp(core * 1.60 + corona * 0.85, 0.0, 2.0);

        vec3 hotCore = param >= 0.5 ? vec3(1.00, 1.00, 0.88) : vec3(0.88, 0.98, 1.00);
        vec3 col = mix(vertexColor.rgb, hotCore, clamp(core * 1.25, 0.0, 1.0)) * intensity;
        float alpha = alphaIn * energy * distFade;
        if (alpha < 0.015) discard;
        fragColor = vec4(clamp(col, 0.0, 2.4), clamp(alpha, 0.0, 1.0));
        return;
    }

    if (mode < 3.5) {
        // MODE 3: 3D Stretched Energy Sparks (v=0 hot tip -> 1 cooling tail)
        float v = texCoord.y;
        float heat = clamp(1.0 - v * 0.85, 0.0, 1.0);
        float flicker = 0.84 + 0.16 * sin(t * 46.0 + texCoord.x * 19.0);
        vec3 hotTip = param >= 0.5 ? vec3(1.00, 1.00, 0.88) : vec3(0.86, 0.97, 1.00);
        vec3 col = mix(vertexColor.rgb, hotTip, smoothstep(0.45, 1.0, heat)) * flicker * intensity;
        float alpha = alphaIn * (0.35 + 0.65 * heat) * distFade;
        if (alpha < 0.015) discard;
        fragColor = vec4(clamp(col, 0.0, 2.4), clamp(alpha, 0.0, 1.0));
        return;
    }

    // MODE 4: Subtle Non-Bloomed Laser Thermal Vaporization Wisp
    vec2 sc = texCoord * 2.0 - 1.0;
    float sr = length(sc);
    if (sr > 1.0) discard;
    float w = fbm(sc * 3.0 + vec2(t * 0.5, -t * 1.1));
    float mask = (1.0 - smoothstep(0.18, 0.98, sr)) * smoothstep(0.22, 0.82, w);
    vec3 col = vertexColor.rgb * (0.72 + 0.35 * w) * intensity;
    float alpha = alphaIn * mask * 0.52 * distFade;
    if (alpha < 0.015) discard;
    fragColor = vec4(clamp(col, 0.0, 1.0), clamp(alpha, 0.0, 0.62));
}
