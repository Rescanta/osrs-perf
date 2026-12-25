#version 330
//MAP
layout(location = 0) in vec3 at;   // z: radius in pixels of the interface; below 0 for the own position, a square
layout(location = 1) in vec4 tint;
out vec2 away;
flat out vec4 color;
flat out float r;
void main() {
  r = at.z * scale;
  away = (corner() * 2 - 1) * (abs(r) + 2 * scale + 1);
  color = tint;
  gl_Position = place(pixel(at.xy) + away);
}
