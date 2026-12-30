#version 150

uniform mat4 u_ModelViewMatrix;
uniform mat4 u_ProjectionMatrix;
uniform mat4 Scopes;

in vec3 inPosition;
in vec4 Color;

noperspective out float edgeDistance;
flat out float kind;

void main() {
    // The first three columns are the active shells. The last holds the shared yaw and pitch rotation.
    vec4 scope = Scopes[gl_InstanceID];
    vec4 rot = Scopes[3];
    vec2 s = scope.z * rot.yw;
    vec3 p = inPosition;
    // Rotate the entire mesh about X, then Y. The edge field travels with the surface.
    float y = rot.z * p.y - s.y * p.z;
    float z = rot.z * p.z + s.y * p.y;
    p = vec3(rot.x * p.x + s.x * z, y, rot.x * z - s.x * p.x);
    gl_Position = u_ProjectionMatrix * u_ModelViewMatrix * vec4(p * scope.x, 1.0);
    // Measure stroke width in screen space along each segment of the spherical seam.
    // Behind the eye, the projected barycentric weight changes sign during clipping.
    edgeDistance = gl_Position.w < 0.0 ? -Color.r : Color.r;
    kind = scope.y;
}
