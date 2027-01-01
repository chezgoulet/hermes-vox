#version 300 es
// The light theme: light becomes ink. The brighter a place would glow, the more of the page it covers.
// What is solid but unlit is shade, in the body's deep colour. Only the eyes, which let nothing
// through at all, are close to black.
precision mediump float;
in vec2 vUv;
uniform sampler2D uScene;
uniform vec3 uDeep;
uniform vec3 uPaper;
out vec4 o;
void main() {
    vec4 s = texture(uScene, vUv);
    float top = max(s.r, max(s.g, s.b));
    vec3 hue = s.rgb / max(top, 1e-3);
    float lit = 1.0 - exp(-top * 1.5);
    float cover = clamp(max(lit, s.a * s.a * 0.65) * 1.25, 0.0, 1.0);
    vec3 shade = mix(uDeep * 0.75 + 0.08, vec3(0.03), smoothstep(0.88, 0.98, s.a));
    vec3 ink = mix(shade, hue * mix(0.25, 0.60, smoothstep(0.05, 0.75, lit)), smoothstep(0.03, 0.30, lit));
    o = vec4(mix(uPaper, ink, cover), 1.0);
}
