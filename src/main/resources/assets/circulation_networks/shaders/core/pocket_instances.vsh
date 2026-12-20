#version 330
#extension GL_ARB_separate_shader_objects : require

#include <minecraft:dynamictransforms.glsl>
#include <minecraft:projection.glsl>
#include <minecraft:light.glsl>
#include <minecraft:fog.glsl>
#include <minecraft:sample_lightmap.glsl>

layout(location = 0) in vec3 Position;
layout(location = 1) in vec4 Color;
layout(location = 2) in vec2 UV0;
layout(location = 3) in ivec2 UV1;
layout(location = 4) in ivec2 UV2;
layout(location = 6) in vec3 Normal;

uniform sampler2D Sampler1;
uniform sampler2D Sampler2;

layout(location = 0) out float sphericalVertexDistance;
layout(location = 1) out float cylindricalVertexDistance;
layout(location = 2) out vec4 vertexColor;
layout(location = 3) out vec4 lightMapColor;
layout(location = 4) out vec4 overlayColor;
layout(location = 5) out vec2 texCoord0;

struct NodeInstance {
    mat4 pose;
    mat3 normalMatrix;
    vec4 light;
};

layout(std140) uniform NodeInstances {
    NodeInstance nodes[64];
};

void main() {
    NodeInstance node = nodes[gl_InstanceIndex];
    vec4 world = node.pose * vec4(Position, 1.0);
    vec3 normal = normalize(node.normalMatrix * Normal);
    gl_Position = ProjMat * ModelViewMat * world;
    sphericalVertexDistance = fog_spherical_distance(world.xyz);
    cylindricalVertexDistance = fog_cylindrical_distance(world.xyz);
    vertexColor = minecraft_mix_light(Light0_Direction, Light1_Direction, normal, Color);
    lightMapColor = sample_lightmap(Sampler2, max(UV2, ivec2(node.light.xy)));
    overlayColor = texelFetch(Sampler1, UV1, 0);
    texCoord0 = UV0;
}
