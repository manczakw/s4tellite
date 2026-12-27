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
    vec2 d = max(abs(p) - vec2(.52,1.85),0.);
    float under = exp(-dot(d,d)*3.3);
    vec2 w = (abs(p-vec2(0.,.0845))-vec2(.773,1.4055))*vec2(5.,3.4);
    float contact = exp(-dot(w,w));
    vec3 bg = vec3(12.,14.,17.)/255.;
    // A soft pool of light with falloff into the surrounding Garage background.
    vec2 sqUV = uv*uv;
    float glow = (1.-sqUV.x*sqUV.x) * (1.-sqUV.y);
    vec3 floorLight = vec3(.285,.322,.371) * glow*glow * (1.-uv.y*.68);
    return (bg + floorLight) * (1.-.84*under)*(1.-.9*contact);
}

// Express reflections in the viewer's horizontal frame so the studio stays
// fixed on screen during an orbit. Offset the ray for a finite dome.
vec3 studio(vec3 r, vec2 axis) {
    vec3 d = normalize(r + (position-vec3(0.,.75,0.))*.155);
    float h = d.y;
    float x = dot(d.xz,vec2(axis.y,-axis.x));
    float z = dot(d.xz,axis);
    float blur = sq(uRough);

    // The main softbox crosses the bonnet. A narrower panel follows the shoulder.
    float top = exp(-sq((h-.51-.164*x)/(.19+blur))) * smoothstep(.18,.8,-z);
    float side = exp(-sq((h-.45+.06*x)/(.108+blur))) * abs(x);
    float rim = exp(-sq((z+.55)/(.12+blur))-sq((h-.15)/(.42+blur))) * smoothstep(.15,.55,x);
    float bounce = exp(-sq((h+.26)/(.097+blur))) * (.36+.64*abs(x));
    float panel = exp(-sq((h-.132-.039*x)/(.051+blur))) * (.9+.1*x)*smoothstep(-1.,-.66,z);
    float softbox = exp(-sq((h-.73)/(.14+blur))) * smoothstep(.1,.75,-x);
    float fill = exp(-sq((z-.11)/(.21+blur))-sq((h-.39)/(.36+blur)))*smoothstep(.2,.8,-x);
    float ceiling = smoothstep(.65,.94,h)*smoothstep(-.3,.28,z);
    return vec3(.73,.84,1.)*(.018+side*.93+rim*3.4+bounce*.94+panel*1.38+fill*1.4)
        + vec3(.95,.97,1.)*(top*1.13+softbox*1.15+ceiling*.69);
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
    vec3 axis = normalize(vec3(eye.x,0.,eye.z));
    float light = .34 + .28*n.y + .24*max(0.,dot(n,axis));
    float edge = pow(1.-min(abs(dot(n,v)),1.),5.);
    vec3 spec = mix(vec3(.045),base,uMetal);
    spec = mix(spec,vec3(.26),edge) * sq(1.-uRough);
    vec3 reflection = studio(reflect(-v,n),axis.xz)*spec;

    // Approximate shade under the roof with a soft volume in model metres.
    float inside = (1.-smoothstep(.58,.78,abs(position.x)))
        * (1.-smoothstep(.78,1.2,abs(position.z+.2)))
        * smoothstep(.5,.75,position.y)*(1.-smoothstep(1.17,1.36,position.y));
    reflection *= 1.-.85*inside;

    // The tinted glass uses 0.55 alpha. Exclude the thin clearcoat on lamps.
    float glazing = step(.5,uBase.a)*(1.-step(1.,uBase.a));
    float sky = smoothstep(.6,.9,n.y) * smoothstep(1.03,1.4,position.y);
    reflection += vec3(.044,.052,.065)*sky*glazing;
    vec3 color = (1.-.50*inside)*base*light*(1.-.5*uMetal) + reflection + uEmission;
    color *= .48+.52*smoothstep(0.,.45,position.y);

    // Roll off strong reflections on chrome while keeping the dark paint distinct.
    color = color*(1.63/(1.+color*1.48)) * mix(vec3(.56),vec3(1.),smoothstep(0.,.053,color));
    gl_FragColor = vec4(pow(max(color,vec3(0.)),vec3(1./2.2)), uBase.a);
}
