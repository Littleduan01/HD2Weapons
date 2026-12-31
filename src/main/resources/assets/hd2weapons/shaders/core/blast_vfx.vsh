#version 150

in vec3 Position;
in vec2 UV0;
in vec4 Color;
in vec4 BlastExtra;

uniform mat4 ModelViewMat;
uniform mat4 ProjMat;

out vec2 texCoord;
out vec4 vertexColor;
out float viewDist;
out vec3 blastArgs;
flat out float blastMode;

void main() {
    vec4 mvPos = ModelViewMat * vec4(Position, 1.0);
    gl_Position = ProjMat * mvPos;
    texCoord = UV0;
    vertexColor = Color;
    viewDist = length(mvPos.xyz);
    blastArgs = BlastExtra.xyz;
    blastMode = BlastExtra.w;
}
