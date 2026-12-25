#version 330
//MAP
layout(location = 0) in vec2 at;
layout(location = 1) in vec4 box;   // from there to the lower left, and the size: in quarter tiles, or pixels of the interface
layout(location = 2) in vec2 look;  // which picture; whether it stays upright
layout(location = 3) in float turned; // to the right, beside the turning of the map
uniform vec2 unit;  // pixels for one of box; texels for it, divided by the size of the texture
out vec3 uv;
void main() {
  vec2 c = corner(), o = (box.xy + c * box.zw) * unit.x;
  float s = sin(turned), k = cos(turned);
  if (look.y == 0) o = turn / tile * (mat2(k, -s, s, k) * o);
  uv = vec3(vec2(c.x * box.z, (1 - c.y) * box.w) * unit.y, look.x);
  gl_Position = place(pixel(at) + o);
}
