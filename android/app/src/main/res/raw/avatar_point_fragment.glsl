#version 300 es
// Light it gives (rgb), and how much it covers of what is behind it (alpha).
precision mediump float;
in vec4 vLight;
in float vEdge;
out vec4 o;
void main() {
    vec2 q = gl_PointCoord * 2.0 - 1.0;
    float d = dot(q, q);
    if (d > 1.0) discard;
    float e = 1.0 - d;
    float a = exp(-d * vEdge) * (vEdge < 9.0 ? e : 1.0) + 0.07 * e * e;
    o = vec4(vLight.rgb * a, vLight.a * exp(-d * 5.0) * e);
}
