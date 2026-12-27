precision highp float;
varying vec3 position, normal, eye;
varying vec4 tangent;
varying vec2 uv;
uniform float uFloor, uMetal, uRough;
uniform vec4 uBase;
uniform vec3 uEmission;
uniform vec2 uMaps;
uniform sampler2D uColorMap, uNormalMap;

float sq(float x) { return x*x; }

vec3 ground() {
    vec3 ray = position - eye;
    vec2 p = (eye - ray * (eye.y/min(-.01,ray.y))).xz;
    vec2 d = max(abs(p) - vec2(.49,1.77),0.);
    float under = exp(-dot(d,d)*2.8);
    vec2 w = (abs(p-vec2(0.,.0845))-vec2(.773,1.4055))*vec2(5.,3.4);
    float contact = exp(-dot(w,w));
    vec3 bg = vec3(12.,14.,17.)/255.;
    float glow = (1.-smoothstep(.38,1.,abs(uv.x))) * (1.-smoothstep(.23,1.,abs(uv.y)));
    return (bg + vec3(.25,.29,.34)*glow*(1.-uv.y*.37))* (1.-.91*under)*(1.-.94*contact);
}

// Approximate a studio dome with long light panels. The GLB has no baked lighting.
vec3 studio(vec3 r) {
    vec3 dir = normalize(r + position*.125);
    float h = dir.y;
    float blur = uRough*uRough;
    float strip = exp(-sq((h-.115-.055*dir.z)/(.018+blur)));
    float wall = smoothstep(.16-blur,.29+blur,h)*(1.-smoothstep(.32-blur,.58+blur,h));
    float skylight = pow(max(0.,dot(dir,vec3(-.25,.84,-.48))), 12.);
    float back = pow(max(0.,dot(dir,vec3(.39,.75,.53))), 20.);
    float lower = exp(-sq((h+.21+.05*dir.x)/(.045+blur)));
    float box = exp(-sq((h+.04*dir.x+.01*dir.z)/(.012+.6*blur)));
    return vec3(.79,.88,1.)*(strip*1.9 + wall*.91 + lower*.26 + box*.62)
        + vec3(.98,.99,1.)*(skylight*2.55 + back*1.75) + vec3(.018);
}

void main() {
    if (uFloor > .5) {
        gl_FragColor = vec4(ground(), 1.);
        return;
    }
    vec3 v = normalize(eye-position);
    vec3 n = normalize(normal);
    if (uMaps.y > .5) {
        vec3 t = normalize(tangent.xyz);
        vec3 sampled = texture2D(uNormalMap, uv).rgb*2.-1.;
        n = normalize(mat3(t, cross(n,t)*tangent.w, n)*sampled);
    }
    if (!gl_FrontFacing) n = -n;
    vec3 base = uBase.rgb;
    if (uMaps.x > .5) base *= pow(texture2D(uColorMap, uv).rgb,vec3(2.2));
    float light = .40 + .38*n.y + .43*max(0.,dot(n,vec3(.40,.64,.65)));
    float edge = pow(1.-clamp(dot(n,v),0.,1.),4.);
    vec3 spec = mix(vec3(.045),base,uMetal);
    spec = mix(spec,vec3(.36),edge) * sq(1.-uRough);
    vec3 reflection = studio(reflect(-v,n))*spec;
    vec3 color = base*(.11+light)*(1.-.45*uMetal) + reflection + uEmission;
    color *= .37+.63*smoothstep(0.,.53,position.y);
    gl_FragColor = vec4(pow(max(color,vec3(0.)),vec3(1./2.2)), uBase.a);
}
