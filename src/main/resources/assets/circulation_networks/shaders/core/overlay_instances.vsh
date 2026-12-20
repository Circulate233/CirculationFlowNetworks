#version 330

#moj_import <minecraft:dynamictransforms.glsl>
#moj_import <minecraft:projection.glsl>
#ifdef CFN_OUTLINE
#moj_import <minecraft:globals.glsl>
#moj_import <minecraft:fog.glsl>
#endif

in vec3 Position;
#ifdef CFN_TEXTURED
in vec2 UV0;
in vec4 Color;
out vec2 texCoord0;
out vec4 vertexColor;
#elif defined(CFN_OUTLINE)
in vec4 Color;
in vec3 Normal;
in float LineWidth;
out float sphericalVertexDistance;
out float cylindricalVertexDistance;
out vec4 vertexColor;
#else
in vec4 Color;
out vec4 vertexColor;
#endif

// Each column holds one affine row. The fourth holds an RGBA multiplier.
layout(std140) uniform OverlayInstances {
    mat4 poses[128];
};

void main() {
    mat4 pose = poses[gl_InstanceID];
    vec4 local = vec4(Position, 1.0);
    vec3 position = vec3(dot(pose[0], local), dot(pose[1], local), dot(pose[2], local));
    vertexColor = Color * pose[3];
#ifdef CFN_TEXTURED
    texCoord0 = UV0;
#endif
#ifdef CFN_OUTLINE
    // Expand the duplicated line endpoints in screen space, as in the vanilla lines pass.
    vec3 edge = transpose(mat3(pose)) * Normal;
    vec4 start = ModelViewMat * vec4(position, 1.0);
    vec4 end = ModelViewMat * vec4(position + edge, 1.0);
    start.xyz *= 255.0 / 256.0;
    end.xyz *= 255.0 / 256.0;
    gl_Position = ProjMat * start;
    vec4 tip = ProjMat * end;
    vec2 delta = (tip.xy / tip.w - gl_Position.xy / gl_Position.w) * ScreenSize;
    vec2 offset = vec2(-delta.y, delta.x) / max(length(delta), 1e-6) * LineWidth / ScreenSize;
    if (offset.x < 0.0) offset = -offset;
    gl_Position.xy += (gl_VertexID % 2 == 0 ? offset : -offset) * gl_Position.w;
    sphericalVertexDistance = fog_spherical_distance(position);
    cylindricalVertexDistance = fog_cylindrical_distance(position);
#else
    gl_Position = ProjMat * ModelViewMat * vec4(position, 1.0);
#endif
}
