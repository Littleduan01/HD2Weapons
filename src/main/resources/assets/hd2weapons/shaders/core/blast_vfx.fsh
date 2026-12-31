#version 150

// BlastParams: x=timeSec, y=intensity, z=passMode, w=heatOrSubmode
// Modes:
//   0 = Volumetric Blackbody Fireball / Incandescent Core Shell (seamless cylindrical/spherical FBM)
//   1 = Shockwave Ring & Pressure Crown (exact outerRadius leading edge + turbulent wake)
//   2 = HEAT Shaped-Charge Jet & Quasar Focused Energy Cone (axial plasma + Mach shock diamonds)
//   3 = Volumetric Billowing Smoke / Mushroom Crown / Flak Puff / Corrosive Mist
//   4 = Electromagnetic Plasma Pulse Shell & Crackling Arc Veins
//   5 = 3D Stretched Sparks / Metallic Spall / Glowing 380mm Ash Flakes
//   6 = Radial Core Detonation Flash / Underwater Pressure Bubble
uniform sampler2D Sampler0; // Pre-baked seamless 256x256 multi-channel noise (textures/vfx/blast_noise.png)

in vec2 texCoord;
in vec4 vertexColor;
in float viewDist;
in vec3 blastArgs;   // per-vertex (timeSec, intensity, param) -> exact batching without uniform changes
flat in float blastMode; // per-primitive mode (0..6)

out vec4 fragColor;

float noise2(vec2 p) {
    return texture(Sampler0, p * 0.0625).r;
}

float fbm(vec2 p) {
    // Two hardware-filtered taps into pre-baked FBM channels replace 16 hash21 evaluations.
    float a = texture(Sampler0, p * 0.125).r;
    float b = texture(Sampler0, p * 0.25 + vec2(0.37, 0.71)).g;
    return a * 0.65 + b * 0.35;
}

// Seamless azimuth-wrapped noise: integer period along u + GL_REPEAT wrap = zero azimuth seam.
float wrapFbm(float u, float v, float scaleU, float scaleV) {
    float ui = max(1.0, floor(scaleU + 0.5));
    vec2 uv = vec2(u * ui, v * scaleV * 0.25);
    float a = texture(Sampler0, uv).r;
    float b = texture(Sampler0, uv * vec2(1.0, 1.9) + vec2(0.23, 0.61)).g;
    return a * 0.6 + b * 0.4;
}

// Physically inspired blackbody temperature ramp (h in [0..1]: dark soot -> ember -> orange -> gold -> white-hot).
vec3 blackbody(float h) {
    float t = clamp(h, 0.0, 1.0);
    vec3 soot   = vec3(0.08, 0.06, 0.06);
    vec3 crimson= vec3(0.82, 0.14, 0.02);
    vec3 orange = vec3(1.00, 0.48, 0.06);
    vec3 gold   = vec3(1.00, 0.86, 0.34);
    vec3 white  = vec3(1.00, 0.99, 0.92);
    if (t < 0.25) return mix(soot, crimson, t / 0.25);
    if (t < 0.52) return mix(crimson, orange, (t - 0.25) / 0.27);
    if (t < 0.80) return mix(orange, gold, (t - 0.52) / 0.28);
    return mix(gold, white, (t - 0.80) / 0.20);
}

void main() {
    float t = blastArgs.x;
    float intensity = clamp(blastArgs.y, 0.1, 3.0);
    float mode = blastMode;
    float param = blastArgs.z;
    float alphaIn = vertexColor.a;
    if (alphaIn <= 0.002) discard;

    // Gentle distant fade only beyond 280 blocks so orbital strikes stay readable across the map.
    float distFade = clamp(1.0 - max(0.0, viewDist - 260.0) / 140.0, 0.0, 1.0);

    if (mode < 0.5) {
        // MODE 0: Volumetric Blackbody Fireball Shell (u=azimuth, v=base->apex, param=heat 0..1)
        float u = texCoord.x;
        float v = texCoord.y;
        float warp = wrapFbm(u, v * 1.4 - t * 2.2, 1.35, 1.6);
        float billow = wrapFbm(u + warp * 0.20, v * 2.1 - t * 3.4 + warp * 0.55, 1.9, 2.5);
        float detail = wrapFbm(u - warp * 0.14, v * 3.8 - t * 5.2, 2.8, 4.0);

        float heatBase = clamp(param, 0.0, 1.0);
        // Bright molten fissures cut through cooling carbon billows as fireball ages.
        float fissure = smoothstep(0.32, 0.84, billow * 0.72 + detail * 0.42);
        float temp = clamp(heatBase * 0.88 + fissure * (0.42 + 0.35 * heatBase) - (1.0 - heatBase) * 0.45, 0.0, 1.0);

        vec3 col = blackbody(temp) * mix(vec3(1.0), vertexColor.rgb, 0.45) * intensity;
        // Soften base & apex transitions; break silhouette organically with FBM threshold.
        float baseSoft = smoothstep(0.0, 0.14, v);
        float shapeMask = smoothstep(0.14, 0.68, billow * 0.75 + detail * 0.35 + heatBase * 0.28);
        float alpha = alphaIn * shapeMask * (0.45 + 0.55 * baseSoft) * distFade;
        if (alpha < 0.015) discard;
        fragColor = vec4(clamp(col, 0.0, 2.2), clamp(alpha, 0.0, 0.96));
        return;
    }

    if (mode < 1.5) {
        // MODE 1: Expanding Shockwave Ring & Pressure Crown (u=azimuth, v=0 inner -> 1 outerRadius edge)
        float u = texCoord.x;
        float v = texCoord.y;
        float turb = wrapFbm(u, v * 2.6 - t * 6.5, 2.2, 3.0);
        // Razor-sharp compressed leading edge right near v = 0.86..0.98, tapering back into turbulent wake.
        float leadEdge = exp(-pow((v - 0.88) / 0.11, 2.0));
        float innerTail = smoothstep(0.0, 0.48, v) * (1.0 - smoothstep(0.86, 1.0, v));
        float outerCut = 1.0 - smoothstep(0.92, 1.0, v);
        float energy = (leadEdge * (0.85 + 0.35 * turb) + innerTail * (0.28 + 0.52 * turb)) * outerCut;

        vec3 hotRim = mix(vertexColor.rgb, vec3(1.00, 0.98, 0.90), clamp(leadEdge * 0.78, 0.0, 1.0));
        vec3 col = hotRim * intensity;
        float alpha = alphaIn * energy * distFade;
        if (alpha < 0.015) discard;
        fragColor = vec4(clamp(col, 0.0, 2.0), clamp(alpha, 0.0, 1.0));
        return;
    }

    if (mode < 2.5) {
        // MODE 2: HEAT Shaped-Charge Jet & Quasar Focused Energy Cone (u=azimuth, v=0 nozzle -> 1 tip)
        float u = texCoord.x;
        float v = texCoord.y;
        float flow1 = wrapFbm(u, v * 4.5 - t * 24.0, 1.6, 2.8);
        float flow2 = wrapFbm(u + 0.27, v * 8.5 - t * 36.0, 2.5, 4.2);
        float turb = 0.58 + 0.30 * flow1 + 0.22 * flow2;

        // Supersonic Mach shock diamonds along the shaped-charge / plasma jet axis.
        float mach = 1.0 + 0.55 * pow(max(0.0, sin(v * 20.0 - t * 28.0)), 4.0) * (1.0 - v * 0.65);
        float nozzleHot = exp(-v * 3.8);
        float axialFade = smoothstep(0.0, 0.06, v) * pow(max(0.0, 1.0 - v), 1.15);

        vec3 outerTint = vertexColor.rgb;
        vec3 coreWhite = vec3(1.00, 0.99, 0.90);
        vec3 col = mix(outerTint, coreWhite, clamp(nozzleHot * 0.82 + (mach - 1.0) * 0.52, 0.0, 1.0)) * intensity;
        float alpha = alphaIn * clamp((axialFade * turb * mach + nozzleHot * 0.68), 0.0, 1.2) * distFade;
        if (alpha < 0.015) discard;
        fragColor = vec4(clamp(col, 0.0, 2.4), clamp(alpha, 0.0, 1.0));
        return;
    }

    if (mode < 3.5) {
        // MODE 3: Volumetric Billowing Smoke / Mushroom Crown / Flak Puff / Corrosive Mist
        // param = internal warm under-glow factor (0..1)
        vec2 c = texCoord * 2.0 - 1.0;
        float r = length(c);
        if (r > 1.0) discard;

        vec2 drift = vec2(t * 0.18, -t * 0.42);
        float w = fbm(c * 2.1 + drift);
        float cloud = fbm(c * 2.9 - drift * 0.65 + vec2(w * 1.1, -w * 0.85));
        float softRad = 1.0 - smoothstep(0.24, 0.98, r);
        float density = softRad * smoothstep(0.18, 0.80, cloud + 0.14 * softRad);

        // Directional top-down lighting + subtle fiery underside glow when detonation is fresh.
        float topLit = clamp(0.55 + c.y * 0.35 + (cloud - 0.5) * 0.45, 0.15, 1.15);
        vec3 smokeCol = vertexColor.rgb * topLit;
        float coreGlow = clamp(param, 0.0, 1.0) * exp(-r * r * 3.2) * smoothstep(0.30, 0.78, cloud);
        smokeCol += vec3(1.00, 0.52, 0.12) * coreGlow * 0.95;

        float alpha = alphaIn * density * distFade;
        if (alpha < 0.015) discard;
        fragColor = vec4(clamp(smokeCol * intensity, 0.0, 1.4), clamp(alpha, 0.0, 0.90));
        return;
    }

    if (mode < 4.5) {
        // MODE 4: Energy Detonation Orbs (u=azimuth, v=latitude)
        //   param < 0.5  -> Cobalt/Electric Blue Plasma Orb & Crackling Lightning Arc Veins (SG-8P, PLAS-45, PLAS-1, PLAS-101)
        //   param >= 0.5 -> Golden-Yellow Solar Laser Explosion Orb (LAS-99 Quasar Cannon)
        float u = texCoord.x;
        float v = texCoord.y;
        if (param >= 0.5) {
            float n1 = wrapFbm(u, v * 2.8 - t * 6.8, 1.8, 2.6);
            float n2 = wrapFbm(u + 0.37, v * 4.8 + t * 10.5, 2.8, 3.8);
            float flare = pow(clamp(1.0 - abs(n2 * 2.0 - 1.0), 0.0, 1.0), 3.6);
            float solarCells = smoothstep(0.20, 0.86, n1 * 0.72 + n2 * 0.38);
            float poleBoost = 0.65 + 0.35 * sin(v * 3.14159);

            vec3 deepAmber  = vec3(1.00, 0.54, 0.02);
            vec3 laserGold  = vec3(1.00, 0.88, 0.14);
            vec3 solarWhite = vec3(1.00, 1.00, 0.84);
            vec3 col = mix(deepAmber, laserGold, clamp(solarCells * 1.15, 0.0, 1.0));
            col = mix(col, solarWhite, clamp(flare * 0.82 + solarCells * 0.28, 0.0, 1.0));
            col *= mix(vec3(1.0), vertexColor.rgb, 0.35) * intensity;

            float alpha = alphaIn * clamp((0.52 + 0.42 * solarCells + flare * 0.55) * poleBoost, 0.0, 1.0) * distFade;
            if (alpha < 0.015) discard;
            fragColor = vec4(clamp(col, 0.0, 2.5), clamp(alpha, 0.0, 1.0));
            return;
        }

        float n1 = wrapFbm(u, v * 3.4 - t * 10.0, 2.1, 3.2);
        float n2 = wrapFbm(u + 0.41, v * 6.0 + t * 14.5, 3.1, 4.8);
        // Dual-layer ridge transform carves vivid electric blue plasma lightning arcs across the sphere.
        float arc1 = pow(clamp(1.0 - abs(n1 * 2.0 - 1.0), 0.0, 1.0), 4.0);
        float arc2 = pow(clamp(1.0 - abs(n2 * 2.0 - 1.0), 0.0, 1.0), 5.0);
        float arcs = clamp(arc1 * 1.25 + arc2 * 0.95, 0.0, 1.6);
        float plasmaCells = smoothstep(0.18, 0.84, n1 * 0.68 + n2 * 0.36);

        vec3 deepCobalt   = vec3(0.05, 0.24, 0.96);
        vec3 electricBlue = vec3(0.18, 0.64, 1.00);
        vec3 arcWhite     = vec3(0.84, 0.96, 1.00);
        vec3 col = mix(deepCobalt, electricBlue, clamp(plasmaCells * 1.15, 0.0, 1.0));
        col = mix(col, vertexColor.rgb, 0.42);
        col = mix(col, arcWhite, clamp(arcs * 0.78, 0.0, 1.0)) * intensity;
        float alpha = alphaIn * clamp(0.42 + plasmaCells * 0.42 + arcs * 0.82, 0.0, 1.0) * distFade;
        if (alpha < 0.015) discard;
        fragColor = vec4(clamp(col, 0.0, 2.4), clamp(alpha, 0.0, 1.0));
        return;
    }

    if (mode < 5.5) {
        // MODE 5: 3D Stretched Sparks / Spall (param < 0.5) & 380mm Glowing Charred Ash Flakes (param >= 0.5)
        if (param >= 0.5) {
            // Drifting charred ash flake with occasional glowing ember vein.
            vec2 c = texCoord * 2.0 - 1.0;
            float r = length(c);
            if (r > 1.0) discard;
            float n = noise2(c * 3.5 + vec2(t * 1.5, -t * 1.2));
            float flake = 1.0 - smoothstep(0.45, 0.96, r + (n - 0.5) * 0.35);
            if (flake < 0.05) discard;
            float emberVein = smoothstep(0.62, 0.92, n) * clamp((param - 0.5) * 2.0, 0.0, 1.0);
            vec3 ashDark = vec3(0.11, 0.10, 0.10);
            vec3 ashGlow = vec3(1.00, 0.42, 0.08);
            vec3 col = mix(ashDark, ashGlow, emberVein) * vertexColor.rgb * intensity;
            fragColor = vec4(clamp(col, 0.0, 1.8), clamp(alphaIn * flake * distFade, 0.0, 0.92));
            return;
        }
        // High-speed 3D metallic spark / spall spindle (v=0 hot front tip -> 1 cooling tail).
        float v = texCoord.y;
        float heat = clamp(1.0 - v * 0.85, 0.0, 1.0);
        float flicker = 0.86 + 0.14 * sin(t * 38.0 + texCoord.x * 17.0);
        vec3 col = mix(vertexColor.rgb, vec3(1.00, 0.99, 0.92), smoothstep(0.45, 1.0, heat)) * flicker * intensity;
        float alpha = alphaIn * (0.35 + 0.65 * heat) * distFade;
        if (alpha < 0.015) discard;
        fragColor = vec4(clamp(col, 0.0, 2.2), clamp(alpha, 0.0, 1.0));
        return;
    }

    // MODE 6: Radial Detonation Core Flash (param < 0.5) & Underwater Cavitation Bubble (param >= 0.5)
    vec2 fc = texCoord * 2.0 - 1.0;
    float fr = length(fc);
    if (fr > 1.0) discard;
    if (param >= 0.5) {
        // Underwater pressure bubble: bright rim + translucent aqua interior.
        float rim = smoothstep(0.55, 0.92, fr) * (1.0 - smoothstep(0.92, 1.0, fr));
        float bubbleCore = exp(-fr * fr * 2.8) * 0.35;
        vec3 col = mix(vec3(0.48, 0.88, 1.00), vec3(0.94, 0.99, 1.00), rim) * vertexColor.rgb * intensity;
        float alpha = alphaIn * clamp(rim * 0.95 + bubbleCore, 0.0, 1.0) * distFade;
        if (alpha < 0.015) discard;
        fragColor = vec4(clamp(col, 0.0, 1.8), clamp(alpha, 0.0, 0.95));
        return;
    }
    float ang = atan(fc.y, fc.x);
    float rays = 0.72 + 0.28 * pow(abs(sin(ang * 5.0 + t * 4.0)), 3.0);
    float core = exp(-fr * fr * 7.5);
    float halo = exp(-fr * 3.2) * rays;
    float energy = clamp(core * 1.35 + halo * 0.65, 0.0, 1.8);
    vec3 fCol = mix(vertexColor.rgb, vec3(1.00, 0.99, 0.94), clamp(core * 1.15, 0.0, 1.0)) * intensity;
    float fAlpha = alphaIn * energy * distFade;
    if (fAlpha < 0.015) discard;
    fragColor = vec4(clamp(fCol, 0.0, 2.2), clamp(fAlpha, 0.0, 1.0));
}
