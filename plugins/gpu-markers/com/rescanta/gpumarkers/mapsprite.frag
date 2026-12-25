#version 330
//MAP
uniform sampler2DArray pictures;
in vec3 uv;
void main() { show(texture(pictures, uv, -.35)); }
