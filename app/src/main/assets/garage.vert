// glTF coordinates in metres. +Z is the nose, +Y is up. Orbit 11 degrees above the horizon.
attribute vec3 aPosition, aNormal;
attribute vec4 aTangent;
attribute vec2 aUV;
uniform float uAspect, uYaw, uFloor;
uniform vec3 uOffset;
varying highp vec3 position, normal, eye;
varying highp vec4 tangent;
varying highp vec2 uv;

void main() {
    float s = sin(uYaw), c = cos(uYaw);
    vec3 right = vec3(s, 0., -c);
    vec3 back = vec3(.98163*c, .19081, .98163*s);
    vec3 up = cross(back, right);
    vec3 target = vec3(0., .655, 0.);
    eye = target + 10.6*back;
    normal = aNormal;
    tangent = aTangent;
    vec2 span = vec2(uAspect, 1.) * max(1.19, (2.68 - .94*s*s*s*s) / uAspect);
    vec2 bias = vec2(.39*s*c, .06*s*s);
    if (uFloor > .5) {
        uv = aPosition.xy;
        vec2 ray = span*uv - bias;
        position = target + right*ray.x + up*ray.y;
        gl_Position = vec4(uv, 0., 1.);
    } else {
        uv = aUV;
        position = aPosition + uOffset;
        vec3 p = position - target;
        float z = dot(p, back);
        float w = 1. - z/10.6;
        gl_Position = vec4((vec2(dot(p,right), dot(p,up)) + bias*w) / span, -z*.2, w);
    }
}
