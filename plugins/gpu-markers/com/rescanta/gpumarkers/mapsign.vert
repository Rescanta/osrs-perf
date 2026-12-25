#version 330
//MAP
layout(location = 0) in vec4 at;  // where the flag stands or the arrow points to; 0 for a flag, 1 for an arrow, 2 for the white one; its direction
out vec2 p;                       // from there in pixels of the interface, along the arrow
flat out float arrow;
void main() {
  arrow = at.z;
  p = arrow > 0 ? mix(vec2(-12.5, -6.5), vec2(2, 6.5), corner()) : mix(vec2(-10, -2), vec2(3, 14), corner());
  float c = cos(at.w), s = sin(at.w);
  gl_Position = place(pixel(at.xy) + mat2(c, s, -s, c) * p * scale);
}
