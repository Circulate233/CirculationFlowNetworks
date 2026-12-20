#version 330

#moj_import <minecraft:dynamictransforms.glsl>
#moj_import <minecraft:projection.glsl>
#moj_import <minecraft:light.glsl>
#moj_import <minecraft:fog.glsl>
#moj_import <minecraft:sample_lightmap.glsl>

in vec3 Position;
in vec4 Color;
in vec2 UV0;
in ivec2 UV1;
in ivec2 UV2;
in vec3 Normal;

uniform sampler2D Sampler1;
uniform sampler2D Sampler2;

out float sphericalVertexDistance;
out float cylindricalVertexDistance;
out vec4 vertexColor;
out vec4 lightMapColor;
out vec4 overlayColor;
out vec2 texCoord0;

struct NodeInstance {
    mat4 pose;
    mat3 normalMatrix;
    vec4 light;
};

layout(std140) uniform NodeInstances {
    NodeInstance nodes[64];
};

void main() {
    NodeInstance node = nodes[gl_InstanceID];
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
