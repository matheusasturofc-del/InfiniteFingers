#version 300 es
precision highp float;
// Todos os efeitos num único passe. Espaço "p": x 0..1, y 0..uAspect, y para baixo
// (o mesmo dos pontos da mão). Cada efeito só custa quando está ligado.
in vec2 vUv;
out vec4 o;

uniform sampler2D uCam;
uniform sampler2D uMask;      // pessoa (1) x fundo (0)
uniform float uAspect, uTime, uCharge, uFistCharge, uHasMask;
uniform float uMenu;          // 1 = fundo do menu no lugar da câmera
uniform int uTech;            // golpe em uBoom: 0 roxo, 1 azul, 2 vermelho
uniform int uStyle;           // 0 cinemático, 1 relâmpago, 2 vazio, 3 galáxia
uniform vec4 uBlue, uRed, uPurple, uInfinity;   // x, y, raio, intensidade
uniform vec4 uBoom, uFlash;                     // x, y, tempo, ligado
uniform vec4 uDomain;                           // x, y, abertura, tempo
uniform vec2 uFist, uMaskCrop;
uniform vec2 uTrailBlue[6];
uniform vec2 uTrailRed[6];

// Modo leve (GPU fraca): mesma aparência, com menos camadas de ruído e partículas.
#ifdef LITE
const int OCTAVES = 3; const float SPARKS = 7.0, SHARDS = 12.0, BOLTS = 0.6;
#else
const int OCTAVES = 4; const float SPARKS = 14.0, SHARDS = 22.0, BOLTS = 1.0;
#endif
const float PI = 3.14159265;
const float TAU = 6.2831853;

float hash(vec2 p) { p = fract(p * vec2(123.34, 456.21)); p += dot(p, p + 45.32); return fract(p.x * p.y); }
vec2 hash2(vec2 p) { return vec2(hash(p), hash(p + 17.7)); }
float noise(vec2 p) {
    vec2 i = floor(p), f = fract(p); f = f * f * (3.0 - 2.0 * f);
    return mix(mix(hash(i), hash(i + vec2(1, 0)), f.x), mix(hash(i + vec2(0, 1)), hash(i + vec2(1, 1)), f.x), f.y);
}
float fbm(vec2 p) {
    float a = 0.5, s = 0.0;
    for (int i = 0; i < OCTAVES; i++) { s += a * noise(p); p = mat2(1.6, 1.2, -1.2, 1.6) * p; a *= 0.5; }
    return s;
}
mat2 rot(float a) { float c = cos(a), s = sin(a); return mat2(c, s, -s, c); }
float seg(vec2 p, vec2 a, vec2 b) {
    vec2 pa = p - a, ba = b - a;
    return length(pa - ba * clamp(dot(pa, ba) / max(dot(ba, ba), 1e-6), 0.0, 1.0));
}
vec3 cam(vec2 p) { return texture(uCam, clamp(vec2(p.x, 1.0 - p.y / uAspect), 0.001, 0.999)).rgb; }

// Raios de luz radiais, com larguras e brilhos irregulares.
float rays(vec2 d, float t, float n) {
    float a = atan(d.y, d.x) / TAU * n;
    float s = 0.0;
    for (int k = 0; k < 2; k++) {
        float q = a * (k == 0 ? 1.0 : 2.0) + (k == 0 ? t : -t * 1.3);
        float m = n * (k == 0 ? 1.0 : 2.0);
        float id = mod(floor(q), m), f = abs(fract(q) - 0.5);
        float h = hash(vec2(id, float(k) + 3.0));
        s += smoothstep(0.08 + 0.3 * h, 0.0, f) * h * h * (0.6 + 0.4 * sin(uTime * (3.0 + 6.0 * h) + id));
    }
    return s;
}

// Anel elétrico: raio perturbado por ruído que dá a volta sem emenda.
float ring(vec2 d, float r, float amp, float width, float seed) {
    float l = length(d); vec2 n = d / max(l, 1e-4);
    float j = (noise(n * 7.0 + seed + uTime * 9.0) - 0.5) + 0.6 * (noise(n * 19.0 - seed - uTime * 14.0) - 0.5);
    return width / (abs(l - r - j * amp) + width * 0.35);
}

// Arcos elétricos saindo do centro.
float bolts(vec2 d, float reach, float count, float seed) {
    float l = length(d), s = 0.0, tick = floor(uTime * 14.0);
    if (l > reach * 1.4) return 0.0;
    count = ceil(count * BOLTS);
    for (float i = 0.0; i < count; i++) {
        float h = hash(vec2(i + seed, tick));
        vec2 q = rot((i + h) / count * TAU) * d;
        if (q.x < 0.0) continue;
        float x = q.x / reach;
        float w = (noise(vec2(q.x / reach * 9.0, h * 90.0)) - 0.5) * 0.45 + (noise(vec2(q.x / reach * 28.0, h * 50.0)) - 0.5) * 0.14;
        float y = q.y / reach - w * smoothstep(0.0, 0.3, x);
        s += 0.006 / (abs(y) + 0.004) * smoothstep(0.7 + 0.3 * h, 0.35, x) * (0.4 + 0.6 * h);
    }
    return s;
}

// Esfera azul (spin +1) ou vermelha (spin -1), no visual do estilo escolhido.
vec3 orb(vec2 p, vec4 b, vec2 trail[6], vec3 col, float spin, inout vec3 base) {
    vec2 d = p - b.xy; float R = b.z, l = length(d) / R;
    vec3 c = vec3(0), hot = mix(col, vec3(1), 0.55);
    float tr = 0.0;
    for (int i = 0; i < 5; i++) {
        float k = 1.0 - float(i) / 5.0;
        tr = max(tr, k * exp(-seg(p, trail[i], trail[i + 1]) / (R * (0.12 + 0.3 * k))));
    }
    c += col * tr * (uStyle == 3 ? 0.45 : 0.9);
    if (l > 7.0) return c * b.w;
    float dim = 1.0;
    if (uStyle == 1) {
        // Relâmpago: núcleo pequeno cuspindo descargas.
        float z = bolts(d, R * 3.3, 7.0, 3.0 + spin * 11.0);
        c += mix(col, vec3(1), clamp(z * 0.2, 0.0, 0.8)) * z * 1.1;
        c += col * exp(-l * 1.2) * 1.3 + col * exp(-l * l * 2.2) * 1.5;
        c += hot * ring(d, R * 0.8, R * 0.7, 0.0022, spin * 5.0) * 0.5 * exp(-l * 0.6);
        c += vec3(1) * smoothstep(0.42, 0.22, l) * 1.8;
    } else if (uStyle == 2) {
        // Vazio: eclipse. Núcleo negro com borda acesa e disco inclinado para o seu lado.
        float sw = fbm(rot(uTime * 2.5 * spin + 2.0 / (l + 0.3)) * d / R * 1.8);
        float disc = length(rot(0.5 * spin) * d * vec2(1.0, 2.8)) / R;
        c += mix(col, hot, sw) * exp(-abs(disc - 1.55) * 3.4) * (0.4 + 1.9 * sw) * 1.3;
        c += hot * exp(-abs(l - 0.84) * 12.0) * 1.9;
        c += col * exp(-l * 0.95) * 1.1;
        float hole = smoothstep(0.82, 0.7, l);
        dim = 1.0 - hole;
        base *= 1.0 - hole * b.w;
    } else if (uStyle == 3) {
        // Galáxia: um braço só. O azul é uma metade da espiral e o vermelho a outra;
        // giram juntos e, na fusão, completam os dois braços do roxo.
        vec2 g = d / (R * 2.7) * vec2(1.0, 1.35);
        float gl = length(g), a = atan(g.y, g.x);
        float arm = pow(0.5 + 0.5 * cos(a - 3.5 * log(gl + 0.12) + uTime * 1.75 + (spin > 0.0 ? 0.0 : PI)), 4.0);
        float dust = 0.35 + fbm(rot(uTime * 0.9) * g * 4.0);
        c += mix(col, hot, exp(-gl * 3.5)) * arm * dust * exp(-gl * 1.9) * 4.6;
        c += col * exp(-gl * 3.2) * 0.8;
        vec2 sg = rot(uTime * 0.8) * g * 9.0; vec2 h = hash2(floor(sg));
        c += hot * smoothstep(0.15, 0.0, length(fract(sg) - 0.25 - 0.5 * h)) * step(0.55, h.x) * exp(-gl * 1.7) * (0.3 + arm) * 2.2;
        c += vec3(1) * exp(-gl * gl * 130.0) * 1.8;
    } else {
        // Cinemático: esfera limpa, feixes finos e um risco de lente.
        float pulse = 1.0 + 0.08 * sin(uTime * 11.0 + spin * 2.0);
        float swirl = noise(rot(uTime * 4.0 * spin + 3.0 / (l + 0.4)) * d / R * 1.6);
        c += col * exp(-l * l * 0.75 / pulse) * 2.4;
        c += col * exp(-l * 0.95) * (0.35 + 0.8 * swirl);
        c += mix(col, hot, 0.4) * rays(d, uTime * 0.12 * spin, 9.0) * exp(-l * 0.75) * 1.1;
        c += hot * exp(-abs(l - 1.25 * pulse) * 14.0) * 0.3;
        c += vec3(1) * smoothstep(0.32, 0.18, l) * 1.8;
        c += col * 0.02 / (abs(d.y / R) + 0.03) * exp(-abs(d.x / R) * 0.8) * 0.9;
        for (float i = 0.0; i < 6.0; i++) {
            float a = uTime * (2.0 + i * 0.5) * spin + i * 1.7;
            float rr = 1.2 + 0.6 * sin(uTime * 1.5 + i * 2.1);
            float q = length(d / R - vec2(cos(a), sin(a) * 0.6) * rr);
            c += mix(col, vec3(1), 0.4) * 0.004 / (q * q + 0.004) * 0.7;
        }
    }
    return c * dim * b.w;
}

// Marca do estilo sobre a explosão do azul e do vermelho. t: força 0..1.
vec3 blastStyle(vec2 d, vec3 col, float t, float spin, inout vec3 base, inout vec3 c) {
    float l = length(d);
    if (uStyle == 1) return mix(col, vec3(1), 0.35) * bolts(d, 0.8, 10.0, 41.0) * 0.9 * t;
    if (uStyle == 2) {
        float hole = smoothstep(0.1, 0.085, l / max(t, 0.05)) * step(0.05, t);
        base *= 1.0 - hole; c *= 1.0 - hole;
        return mix(col, vec3(1), 0.6) * exp(-abs(l / max(t, 0.05) - 0.105) * 90.0) * 1.8 * t;
    }
    if (uStyle == 3) {
        float a = atan(d.y, d.x);
        float arm = pow(0.5 + 0.5 * cos(a - 3.5 * log(l * 2.2 + 0.12) + uTime * 5.0 * spin), 6.0);
        vec2 sg = rot(uTime * 0.6 * spin) * d * 22.0; vec2 h = hash2(floor(sg));
        float st = smoothstep(0.14, 0.0, length(fract(sg) - 0.25 - 0.5 * h)) * step(0.6, h.x);
        return (mix(col, vec3(1), 0.3) * arm * 1.5 + vec3(1.0, 0.9, 1.0) * st * 1.6) * exp(-l * 2.0) * t;
    }
    return vec3(0);
}

const vec3 VIOLET = vec3(0.62, 0.16, 1.0);
const vec3 PINK = vec3(1.0, 0.42, 1.0);

vec3 purpleFx(vec2 p, inout vec3 base) {
    vec2 d = p - uPurple.xy; float R = uPurple.z, l = length(d) / R, i = uPurple.w;
    float c1 = 0.35 + 0.65 * uCharge;
    base = mix(base, base * vec3(0.62, 0.42, 0.85) + vec3(0.05, 0.0, 0.1), i * 0.75 * c1);
    vec3 c = VIOLET * exp(-l * 1.1) * 0.55 * c1;
    if (uStyle == 1) {
        float b = bolts(d, R * 1.5, 9.0, 1.0);
        c += mix(VIOLET, vec3(1), clamp(b * 0.22, 0.0, 1.0)) * b * 1.25;
        c += mix(VIOLET, vec3(1), 0.3) * exp(-l * l * 14.0) * 1.6;
        c += PINK * ring(d, R * 0.42, R * 0.3, 0.0025, 4.0) * 0.4 * exp(-l);
        c += vec3(1) * smoothstep(0.17, 0.08, l) * 1.6;
    } else if (uStyle == 2) {
        float disc = length(d * rot(0.35) * vec2(1.0, 2.6)) / R;
        float sw = fbm(rot(uTime * 2.0 + 2.5 / (l + 0.2)) * d / R * 3.0);
        c += mix(VIOLET, vec3(1.0, 0.75, 1.0), sw) * exp(-abs(disc - 0.72) * 6.0) * (0.5 + 1.5 * sw) * 1.3;
        c += PINK * exp(-abs(l - 0.37) * 26.0) * 1.8;
        c += VIOLET * rays(d, uTime * 0.12, 12.0) * exp(-l * 1.4) * 0.9;
        float hole = smoothstep(0.36, 0.31, l) * i;
        base *= 1.0 - hole; c *= 1.0 - hole;
        c += VIOLET * exp(-l * 14.0) * hole * 0.6;
    } else if (uStyle == 3) {
        if (l < 2.2) {
            vec2 g = d / R * vec2(1.0, 1.35);
            float gl = length(g), a = atan(g.y, g.x);
            float arm = pow(0.5 + 0.5 * cos(2.0 * a - 7.0 * log(gl + 0.12) + uTime * 3.5), 3.0);
            float dust = fbm(rot(uTime * 0.9) * g * 4.0);
            c += mix(vec3(0.25, 0.3, 1.0), PINK, smoothstep(1.2, 0.1, gl)) * arm * dust * exp(-gl * 1.7) * 4.2;
            vec2 sg = rot(uTime * 0.8) * g * 11.0; vec2 h = hash2(floor(sg));
            float st = length(fract(sg) - 0.25 - 0.5 * h);
            c += vec3(1.0, 0.9, 1.0) * smoothstep(0.13, 0.0, st) * step(0.62, h.x) * exp(-gl * 1.3) * 2.0;
        }
        c += mix(PINK, vec3(1), 0.6) * exp(-l * l * 40.0) * 2.0;
    } else {
        float r = rays(d, uTime * 0.1, 11.0);
        c += mix(VIOLET, PINK, 0.35) * r * exp(-l * 0.55) * 1.15 * c1;
        vec2 ax = rot(0.62) * d;
        c += mix(VIOLET, PINK, 0.5) * exp(-abs(ax.y) / (R * 0.05 + abs(ax.x) * 0.1)) * exp(-l * 0.6) * step(ax.x, 0.0) * 0.8;
        c += PINK * ring(d, R, R * 0.05, 0.0028, 0.0) * 0.5;
        c += VIOLET * smoothstep(1.0, 0.98, l) * l * l * 0.25;
        c += mix(VIOLET, vec3(1), 0.4) * exp(-l * l * 60.0) * 1.8;
        c += vec3(1) * smoothstep(0.075, 0.04, l) * 1.5;
    }
    // Partículas sendo sugadas para o centro.
    if (l < 2.0) for (float k = 0.0; k < SPARKS; k++) {
        float h = hash(vec2(k, 5.0)), t = fract(uTime * (0.6 + 0.5 * h) + h * 7.0);
        float a = h * TAU * 5.0 + t * 2.5;
        vec2 q = vec2(cos(a), sin(a)) * (1.0 - t) * 1.5;
        vec2 e = d / R - q;
        c += PINK * 0.0011 / (dot(e, e) + 0.0008) * t * 0.8;
    }
    return c * i;
}

vec3 boomFx(vec2 p, inout vec3 base) {
    float t = uBoom.z; vec2 d = p - uBoom.xy; float l = length(d);
    float fade = smoothstep(1.8, 0.75, t);
    float grow = 1.0 - exp(-t * 5.0);
    base = mix(base, base * vec3(0.75, 0.5, 1.0) + vec3(0.3, 0.08, 0.55), fade * 0.8);
    vec3 c = vec3(0);
    float core = 0.38 * grow * (1.0 - 0.45 * smoothstep(0.7, 1.8, t));
    c += vec3(1.0, 0.95, 1.0) * smoothstep(core * 1.15, core * 0.6, l) * 2.0;
    c += PINK * exp(-max(l - core, 0.0) * 5.0) * 0.9;
    c += mix(VIOLET, vec3(1.0, 0.75, 1.0), 0.45) * rays(d, 0.15 * uTime, 18.0) * exp(-l * 0.8) * 1.9;
    for (float k = 0.0; k < 3.0; k++) {
        float r = (t - k * 0.09) * (0.95 - k * 0.12);
        if (r > 0.0) c += PINK * ring(d, r + 0.1, 0.06, 0.0045, k * 9.0) * 0.55 * smoothstep(1.9, 0.6, r);
    }
    c += vec3(1.0, 0.9, 1.0) * exp(-t * 9.0) * 0.6;
    float dark = 0.0;
    for (float k = 0.0; k < SHARDS; k++) {
        vec2 h = hash2(vec2(k, 2.0));
        float a = h.x * TAU, v = 0.35 + 1.3 * h.y;
        vec2 q = d - vec2(cos(a), sin(a)) * v * grow * 0.9 - vec2(0, 0.22 * t * t);
        q = rot(t * 7.0 * (h.x - 0.5) + a) * q;
        q.x *= 1.0 + 1.5 * h.y;
        dark = max(dark, smoothstep(0.004, 0.0, abs(q.x) + abs(q.y) * 0.7 - 0.012 - 0.014 * h.x));
    }
    c *= fade;
    base *= 1.0 - dark * fade; c *= 1.0 - dark;
    return c;
}

// Quanto o azul está puxando agora: cresce, segura e some na implosão.
float pull(float t) { return smoothstep(0.0, 0.5, t) * smoothstep(1.55, 1.42, t); }

const vec3 AZURE = vec3(0.04, 0.22, 1.0);

// Lapso azul: vórtice que suga tudo e implode.
vec3 blueBoomFx(vec2 p, inout vec3 base) {
    float t = uBoom.z, k = pull(t); vec2 d = p - uBoom.xy; float R = 0.3, l = length(d) / R;
    base = mix(base, base * vec3(0.4, 0.55, 0.95) + vec3(0.0, 0.01, 0.06), 0.75 * max(k, smoothstep(1.9, 1.5, t) * step(1.4, t)));
    vec3 c = vec3(0);
    if (l < 5.0) {
        float a = atan(d.y, d.x), tw = 3.4 * log(l + 0.1);
        float arm = pow(0.5 + 0.5 * cos(3.0 * a + 3.0 * tw + uTime * 9.0), 4.0);
        float dust = fbm(rot(uTime * 2.5 + tw) * d / R * 3.0);
        c += mix(AZURE, vec3(0.6, 0.85, 1.0), arm * exp(-l)) * (arm * 1.3 + 0.35) * dust * exp(-l * 0.95) * 4.0;
        c += AZURE * exp(-l * 1.3) * 1.3;
        c += vec3(0.75, 0.9, 1.0) * exp(-abs(l - 0.36 - 0.03 * sin(uTime * 20.0)) * 22.0) * 0.9;
        c += vec3(1) * smoothstep(0.26, 0.12, l) * 2.0;
        // Ondas correndo para dentro.
        c += AZURE * pow(0.5 + 0.5 * sin(l * 9.0 + uTime * 16.0), 10.0) * exp(-l * 0.9) * 0.8;
    }
    // Destroços caindo em espiral para o centro.
    float dark = 0.0;
    for (float i = 0.0; i < SHARDS; i++) {
        vec2 h = hash2(vec2(i, 8.0));
        float f = fract(t * (0.7 + 0.5 * h.y) + h.x), r = (1.0 - f * f) * (0.55 + 0.7 * h.y), a = h.x * TAU + f * f * 4.0;
        vec2 q = rot(a + t * 6.0) * (d - vec2(cos(a), sin(a)) * r);
        float s = 0.004 + 0.009 * h.y * (1.0 - f);
        dark = max(dark, smoothstep(0.003, 0.0, abs(q.x) + abs(q.y) * 0.6 - s) * smoothstep(0.0, 0.1, f));
    }
    base *= 1.0 - dark * k; c *= (1.0 - dark * 0.9) * k;
    c += blastStyle(d, AZURE, k, 1.0, base, c);
    // Implosão: tudo fecha num ponto e escapa um anel.
    float e = t - 1.45;
    if (e > -0.1) {
        float dl = length(d), glow = exp(-abs(e) * 9.0);
        c += vec3(0.75, 0.88, 1.0) * exp(-dl * dl * 40.0) * glow * 3.0 + AZURE * exp(-dl * 4.0) * glow * 1.6;
        if (e > 0.0) c += mix(AZURE, vec3(1), 0.35) * ring(d, e * 2.4, 0.03, 0.006, 2.0) * smoothstep(0.42, 0.0, e);
    }
    return c;
}

// Reversão vermelha: estouro que empurra tudo para fora.
vec3 redBoomFx(vec2 p, inout vec3 base) {
    float t = uBoom.z; vec2 d = p - uBoom.xy; float l = length(d);
    float fade = smoothstep(1.3, 0.35, t), grow = 1.0 - exp(-t * 9.0);
    vec3 RED = vec3(1.0, 0.0, 0.015);
    base = mix(base, base * vec3(0.75, 0.2, 0.2) + vec3(0.06, 0.0, 0.0), fade * 0.85);
    vec3 c = RED * exp(-l * 3.2) * 1.5;
    float core = 0.2 * grow * (1.0 - 0.6 * smoothstep(0.15, 1.0, t));
    c += vec3(1.0, 0.85, 0.8) * smoothstep(core * 1.3, core * 0.5, l) * 2.2;
    c += mix(RED, vec3(1.0, 0.4, 0.2), 0.15) * rays(d, 0.0, 15.0) * exp(-l * 1.5) * smoothstep(t * 0.5 - 0.15, t * 0.5 + 0.1, l) * 2.2;
    float fire = fbm(d * 9.0 / (0.4 + grow) - vec2(0.0, uTime * 2.0));
    c += vec3(1.0, 0.1, 0.02) * fire * fire * smoothstep(0.55 * grow, 0.1 * grow, l) * 2.6;
    for (float k = 0.0; k < 2.0; k++) {
        float r = (t - k * 0.07) * 2.1;
        if (r > 0.0) c += mix(RED, vec3(1.0, 0.7, 0.6), 0.35) * ring(d, r, 0.035, 0.009, 5.0 + k * 8.0) * smoothstep(1.7, 0.3, r);
    }
    for (float i = 0.0; i < SPARKS; i++) {
        vec2 h = hash2(vec2(i, 21.0)); float a = h.x * TAU; vec2 n = vec2(cos(a), sin(a));
        float r = grow * (0.35 + 0.9 * h.y);
        c += vec3(1.0, 0.35, 0.2) * 0.0035 / (seg(d, n * r * 0.86, n * r) + 0.0025) * 0.5;
    }
    c += blastStyle(d, RED, smoothstep(0.0, 0.12, t), -1.0, base, c);
    c += vec3(1.0, 0.6, 0.55) * exp(-t * 16.0) * 0.7;
    return c * fade;
}

// Barreira: hexágonos numa cúpula que refrata a imagem.
vec3 infinityFx(vec2 p) {
    vec2 d = p - uInfinity.xy; float R = uInfinity.z, l = length(d) / R, i = uInfinity.w;
    if (l > 1.6) return vec3(0);
    float open = smoothstep(0.0, 1.0, i);
    float edge = l / max(open, 0.01);
    vec3 col = vec3(0.25, 0.65, 1.0);
    vec2 q = d / R * 7.0 * (1.0 - 0.28 * l * l);
    vec2 s = vec2(1.0, 1.7320508);
    vec2 a = mod(q, s) - s * 0.5, b = mod(q - s * 0.5, s) - s * 0.5;
    vec2 g = dot(a, a) < dot(b, b) ? a : b; vec2 id = q - g; g = abs(g);
    float hex = max(dot(g, normalize(s)), g.x);
    float line = smoothstep(0.4, 0.5, hex);
    float wave = pow(0.5 + 0.5 * sin(l * 15.0 - uTime * 5.0), 4.0);
    float cell = pow(hash(id + floor(uTime * 3.0)), 6.0);
    float inside = smoothstep(1.0, 0.94, edge);
    vec3 c = col * (line * (0.12 + 0.75 * wave * l + 0.3 * l * l) + cell * 0.35 * l) * inside;
    c += col * l * l * 0.25 * inside;
    c += mix(col, vec3(1), 0.5) * exp(-abs(edge - 0.97) * 45.0) * 0.9;
    c += col * exp(-abs(edge - 0.97) * 9.0) * 0.35;
    return c * i;
}

const vec3 BLOOD = vec3(1.0, 0.05, 0.12);

vec3 flashFx(vec2 p, inout vec3 base) {
    float t = uFlash.z; vec2 d = p - uFlash.xy; float l = length(d);
    float k = smoothstep(0.7, 0.1, t);
    // Um quadro em negativo dá o "impacto" de anime.
    float g = dot(base, vec3(0.3, 0.6, 0.1));
    if (t < 0.09) base = vec3(1.0 - g) * vec3(1.0, 0.85, 0.85);
    else base = mix(base, vec3(g) * vec3(0.5, 0.1, 0.13), k * 0.85);
    float b = bolts(d, 0.95, 10.0, 7.0), b2 = bolts(d, 0.7, 7.0, 31.0);
    base *= 1.0 - clamp(b * 0.9, 0.0, 1.0) * k;
    vec3 c = BLOOD * (smoothstep(0.25, 0.8, b) * smoothstep(3.0, 0.9, b) + b2) * 1.4;
    c += vec3(1.0, 0.8, 0.8) * exp(-l * l * 60.0) * (1.0 - smoothstep(0.0, 0.35, t)) * 2.0;
    c += BLOOD * ring(d, t * 1.6, 0.08, 0.006, 3.0) * 0.6;
    return c * k;
}

vec3 stars(vec2 p, float n) {
    vec2 g = p * n, id = floor(g); vec2 h = hash2(id);
    float d = length(fract(g) - 0.2 - 0.6 * h);
    float tw = 0.6 + 0.4 * sin(uTime * (1.0 + 4.0 * h.x) + h.y * TAU);
    return mix(vec3(0.6, 0.75, 1.0), vec3(1.0, 0.85, 0.95), h.y) * smoothstep(0.09 * h.x + 0.02, 0.0, d) * step(0.55, h.y) * tw;
}

// Vazio infinito: espaço profundo, buraco negro com disco e luz correndo para ele.
vec3 voidWorld(vec2 p) {
    float t = uDomain.w;
    vec2 c0 = vec2(0.5, uAspect * 0.3), d = p - c0;
    float l = length(d), R = 0.17 * smoothstep(0.3, 1.8, t);
    vec2 bent = d * (1.0 - R * R * 1.6 / (l * l + 0.004));
    vec2 q = rot(uTime * 0.03) * bent;
    vec3 c = vec3(0.012, 0.01, 0.04);
    float n1 = fbm(q * 2.2 + 3.0), n2 = fbm(q * 3.7 - 8.0 + n1);
    c += vec3(0.10, 0.14, 0.62) * n1 * n1 * 1.25 + vec3(0.5, 0.08, 0.62) * n2 * n2 * n1 * 1.9 + vec3(0.1, 0.5, 0.75) * pow(n2, 5.0) * 2.0;
    c += stars(q + 5.0, 16.0) + stars(q * 1.3 + 9.0, 34.0) * 0.7;
    // Túnel de luz sendo tragado.
    float a = atan(bent.y, bent.x) / TAU * 60.0, id = mod(floor(a), 60.0), h = hash(vec2(id, 9.0));
    float run = fract(log(l + 0.02) * 0.55 + uTime * (0.25 + 0.4 * h) + h * 5.0);
    c += mix(vec3(0.3, 0.5, 1.0), vec3(0.9, 0.5, 1.0), h) * smoothstep(0.45, 0.0, abs(fract(a) - 0.5)) * pow(run, 9.0) * step(0.45, h) * smoothstep(0.1, 0.9, l) * 0.9;
    if (R > 0.001) {
        vec2 e = rot(-0.28) * d / R;
        float disc = length(e * vec2(1.0, 4.2));
        float flow = fbm(vec2(atan(e.y * 4.2, e.x) * 2.0 + uTime * 2.4, disc * 3.0));
        float band = smoothstep(1.15, 1.5, disc) * smoothstep(3.4, 1.6, disc);
        vec3 hot = mix(vec3(0.45, 0.35, 1.0), vec3(1.0, 0.92, 1.0), flow);
        float hole = smoothstep(1.03, 0.97, l / R);
        c *= 1.0 - hole;
        c += hot * exp(-abs(l / R - 1.08) * 16.0) * 1.3;
        c += hot * exp(-max(l / R - 1.0, 0.0) * 2.2) * 0.4 * (1.0 - hole);
        float front = (e.y > 0.0) ? 1.0 : 1.0 - hole;
        c += hot * band * (0.35 + 1.5 * flow) * front * 1.1;
    }
    return c;
}

void main() {
    vec2 p = vec2(vUv.x, (1.0 - vUv.y) * uAspect);

    // Tremor de câmera em impactos.
    float hit = uTech == 1 ? pull(uBoom.z) * 0.25 + exp(-abs(uBoom.z - 1.45) * 8.0) * 0.8 : exp(-uBoom.z * 3.5);
    float shake = uBoom.w * hit * 0.02 + uFlash.w * exp(-uFlash.z * 7.0) * 0.025
        + uPurple.w * uCharge * 0.0018;
    if (uDomain.w > 0.0) shake += 0.012 * exp(-abs(uDomain.w - 0.5) * 5.0);
    float sk = floor(uTime * 40.0);
    p += (vec2(hash(vec2(sk, 1.0)), hash(vec2(sk, 2.0))) - 0.5) * 2.0 * shake;

    // Distorções da imagem da câmera.
    vec2 s = p; float ca = 0.0;
    if (uPurple.w > 0.0) {
        vec2 d = p - uPurple.xy; float l = length(d) / uPurple.z;
        s += d * exp(-l * l * 1.4) * uPurple.w * (uStyle == 2 ? 0.75 : 0.3);
    }
    if (uInfinity.w > 0.0) {
        vec2 d = p - uInfinity.xy; float l = length(d) / uInfinity.z;
        if (l < 1.0) s -= d * (0.16 * l * l + 0.025 * sin(l * 22.0 - uTime * 6.0)) * uInfinity.w;
    }
    // O azul dobra a imagem para dentro já em voo; o vermelho empurra para fora.
    if (uBlue.w > 0.01) { vec2 d = p - uBlue.xy; float l = length(d) / (uBlue.z * 3.2); s += d * exp(-l * l * 2.0) * 0.45 * uBlue.w; }
    if (uRed.w > 0.01) { vec2 d = p - uRed.xy; float l = length(d) / (uRed.z * 3.2); s -= d * exp(-l * l * 2.0) * 0.35 * uRed.w; }
    if (uBoom.w > 0.0 && uTech == 1) {
        vec2 d = p - uBoom.xy; float l = length(d), k = pull(uBoom.z);
        s = uBoom.xy + rot(-1.6 * k * exp(-l * 3.5)) * d * (1.0 + 1.5 * k * exp(-l * 2.8));
        ca = 0.006 * k;
    } else if (uBoom.w > 0.0 && uTech == 2) {
        vec2 d = p - uBoom.xy; float l = length(d), w = l - uBoom.z * 2.1;
        s -= d / max(l, 1e-3) * (exp(-w * w * 45.0) * 0.13 + 0.12 * exp(-l * 3.0)) * exp(-uBoom.z * 2.2);
        ca = 0.022 * exp(-uBoom.z * 4.0);
    } else if (uBoom.w > 0.0) {
        vec2 d = p - uBoom.xy; float l = length(d), w = l - uBoom.z * 1.3;
        s -= d / max(l, 1e-3) * exp(-w * w * 60.0) * 0.07 * exp(-uBoom.z * 1.2);
        ca = 0.012 * exp(-uBoom.z * 3.0);
    }
    if (uFlash.w > 0.0) ca = max(ca, 0.02 * exp(-uFlash.z * 6.0));

    vec3 base = uMenu > 0.5 ? 1.0 - exp(-voidWorld(s) * 0.75) : cam(s);
    if (ca > 0.001) { base.r = cam(s + vec2(ca, 0)).r; base.b = cam(s - vec2(ca, 0)).b; }

    vec3 add = vec3(0);
    if (uDomain.z > 0.0) {
        float k = uDomain.z * uDomain.z * (3.0 - 2.0 * uDomain.z);
        vec2 d = p - uDomain.xy; float r = k * 2.6;
        float inside = smoothstep(r, r - 0.03, length(d) + 0.05 * (noise(d * 12.0 + uTime) - 0.5));
        // Recorte largo e borrado, só para clarear quem está na frente: o domínio é translúcido,
        // então um erro da silhueta vira uma variação suave em vez de um buraco.
        float m = 0.0;
        for (int i = 0; i < 4; i++) {
            vec2 o4 = vec2(i < 2 ? -0.018 : 0.018, (i & 1) == 0 ? -0.018 : 0.018);
            m += 0.25 * texture(uMask, (vec2(s.x + o4.x, (s.y + o4.y) / uAspect) - 0.5) * uMaskCrop + 0.5).r;
        }
        float person = uHasMask * smoothstep(0.15, 0.85, m);
        vec3 lit = base * vec3(0.78, 0.78, 1.05);
        vec3 world = 1.0 - exp(-voidWorld(p) * 1.2);
        // Camada de luz: a câmera escurece e continua visível atrás das estrelas.
        vec3 w = lit * mix(0.5, 0.92, person); vec3 v = world * mix(0.8, 0.22, person);
        base = mix(base, w + v - w * v, inside);
        add += mix(vec3(0.4, 0.5, 1.0), vec3(1), 0.4) * exp(-abs(length(d) - r) * 22.0) * (1.0 - smoothstep(0.85, 1.0, uDomain.z)) * 1.6;
        if (uDomain.w < 0.6) add += vec3(0.9, 0.92, 1.0) * exp(-uDomain.w * 9.0) * 0.8;
    }

    if (uBlue.w > 0.01) add += orb(p, uBlue, uTrailBlue, vec3(0.03, 0.17, 1.0), 1.0, base);
    if (uRed.w > 0.01) add += orb(p, uRed, uTrailRed, vec3(1.0, 0.015, 0.05), -1.0, base);
    if (uPurple.w > 0.01) add += purpleFx(p, base);
    if (uInfinity.w > 0.01) add += infinityFx(p);
    if (uFistCharge > 0.01) {
        vec2 d = p - uFist; float l = length(d);
        float b = bolts(d, 0.3, 6.0, 13.0) * uFistCharge;
        base *= 1.0 - 0.6 * uFistCharge * exp(-l * 5.0);
        add += BLOOD * (b * 0.7 + exp(-l * 11.0) * 0.45 * uFistCharge);
    }
    if (uFlash.w > 0.0) add += flashFx(p, base);
    if (uBoom.w > 0.0) add += uTech == 1 ? blueBoomFx(p, base) : uTech == 2 ? redBoomFx(p, base) : boomFx(p, base);

    // Mistura de luz com ombro suave, para o brilho estourar para branco sem perder a cor.
    add = max(add, 0.0);
    vec3 lum = 1.0 - exp(-add * 1.35);
    vec3 c = base + lum - base * lum;
    c += (hash(vUv * 913.0 + fract(uTime)) - 0.5) / 255.0;
    o = vec4(c, 1.0);
}
