#version 330
//MAP
layout(location = 0) in vec2 at;
layout(location = 1) in vec4 tint;
out vec4 color;
void main() {
  color = vec4(tint.rgb * tint.a, tint.a);
  gl_Position = place(pixel(at));
}
