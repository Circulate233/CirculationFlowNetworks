#version 330
#extension GL_ARB_separate_shader_objects : require

uniform sampler2D DepthSampler;

layout(location = 0) in vec4 vertexColor;

layout(location = 0) out vec4 fragColor;

void main() {
    ivec2 pixel = ivec2(gl_FragCoord.xy);
    float sceneDepth = texelFetch(DepthSampler, pixel, 0).r;
    float fragmentDepth = gl_FragCoord.z;
    float depthDelta = sceneDepth - fragmentDepth;
    float depthBand = clamp(fwidth(sceneDepth) * 1.5, 0.00003, 0.00016);
    float depthBias = max(depthBand * 0.4, 0.00002);

    if (sceneDepth <= 0.000001 || depthDelta <= depthBias || depthDelta >= depthBias + depthBand) {
        discard;
    }

    float fade = 1.0 - smoothstep(depthBias, depthBias + depthBand, depthDelta);
    fragColor = vec4(vertexColor.rgb, vertexColor.a * fade);
}
