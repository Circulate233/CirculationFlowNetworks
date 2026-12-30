#version 150

uniform sampler2D u_DepthTexture;
uniform float u_DepthScale;

noperspective in float edgeDistance;
flat in float kind;

out vec4 fragColor;

void main() {
    float scene = texelFetch(u_DepthTexture, ivec2(gl_FragCoord.xy), 0).r;
    float gap = scene - gl_FragCoord.z;
    float band = u_DepthScale * gl_FragCoord.w * gl_FragCoord.w;

    // The seam is the zero set of an interpolated distance. Evaluate derivatives before branching.
    vec2 gradient = vec2(dFdx(edgeDistance), dFdy(edgeDistance));
    // Bound the stroke on edge-on triangles so distant seams cannot light up the silhouette.
    float gradientSq = min(dot(gradient, gradient), 0.08 * 0.08);
    vec3 fill = kind == 0.0 ? vec3(0.0, 0.08, 0.16)
              : kind == 1.0 ? vec3(0.08, 0.04, 0.16) : vec3(0.0, 0.1, 0.02);
    // Most fragments need just the premultiplied fill, outside the 1.5-pixel antialiasing band.
    if (gap > band && edgeDistance * edgeDistance >= 2.25 * gradientSq) {
        fragColor = vec4(fill, 0.2);
        return;
    }

    vec3 wire = kind == 0.0 ? vec3(0.4, 0.8, 1.0)
              : kind == 1.0 ? vec3(0.8, 0.6, 1.0) : vec3(0.4, 1.0, 0.4);
    if (gap <= band) {
        fragColor = vec4(min(wire * 1.3, vec3(1.0)), 1.0);
        return;
    }

    float pixels = edgeDistance * inversesqrt(max(gradientSq, 1e-14));
    float wireAlpha = 0.8 * clamp(1.5 - pixels, 0.0, 1.0);
    fragColor = mix(vec4(fill, 0.2), vec4(wire, 1.0), wireAlpha);
}
