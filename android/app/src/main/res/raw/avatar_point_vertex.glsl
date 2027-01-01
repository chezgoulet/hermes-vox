#version 300 es
// One particle of an avatar. The eye is five units away, so the plane at depth 0 keeps its size.
layout(location=0) in vec4 aPlace;
layout(location=1) in vec4 aLight;
uniform vec2 uScale;
uniform float uSize;
out vec4 vLight;
out float vEdge;
void main() {
    float f = 5.0 / (5.0 - min(aPlace.z, 3.5));
    gl_Position = vec4(aPlace.xy * f * uScale, 0.0, 1.0);
    gl_PointSize = abs(aPlace.w) * uSize * f;
    vLight = aLight;
    vEdge = aPlace.w < 0.0 ? 4.5 : 15.0;
}
