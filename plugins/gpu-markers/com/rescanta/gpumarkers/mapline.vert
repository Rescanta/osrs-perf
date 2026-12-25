#version 330
//MAP
// One record is a line, always the same width on the screen
layout(location = 0) in vec4 ends;
layout(location = 1) in vec4 tint;
uniform vec3 wide;  // in pixels: the line, and how much further the dark one below it reaches; how dark that is, or 0 for the line itself
out vec2 along;
flat out float far;
flat out vec4 color;
void main() {
  vec2 a = pixel(ends.xy), b = pixel(ends.zw), d = b - a;
  far = length(d);
  d = far > 1e-4 ? d / far : vec2(1, 0);
  float r = wide.x / 2 + wide.y + 1;
  vec2 c = corner();
  along = vec2(mix(-r, far + r, c.x), mix(-r, r, c.y));
  color = tint;
  gl_Position = place(a + d * along.x + vec2(-d.y, d.x) * along.y);
}
