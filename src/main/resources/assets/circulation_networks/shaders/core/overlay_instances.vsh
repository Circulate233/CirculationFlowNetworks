#version 150
#extension GL_ARB_explicit_attrib_location : require

in vec3 Position;
layout(location = 8) in mat4 InstanceMatrix;
uniform mat4 ModelViewMat;
uniform mat4 ProjMat;
uniform vec4 UvRect;

out vec4 vertexColor;
out vec2 texCoord0;

void main() {
    vec4 p = vec4(Position, 1.0);
    vec3 world = vec3(dot(InstanceMatrix[0], p), dot(InstanceMatrix[1], p), dot(InstanceMatrix[2], p));
    gl_Position = ProjMat * ModelViewMat * vec4(world, 1.0);
    vertexColor = InstanceMatrix[3];
    texCoord0 = mix(UvRect.xy, UvRect.zw, Position.xy * 0.5 + 0.5);
}
