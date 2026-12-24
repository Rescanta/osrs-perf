#version 330
// Characters to be outlined, two bits each.
layout(location = 0) in vec3 place;
layout(location = 1) in int bits;

//CAMERA
flat out uint bit;

void main() {
  gl_Position = at(place);
  gl_Position.z = gl_Position.w - NEAR;
  bit = uint(bits);
}
