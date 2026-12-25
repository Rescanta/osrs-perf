#version 330
//MAP
layout(location = 0) in vec2 at;    // the middle of its baseline
layout(location = 1) in vec4 box;   // around that point: left, top, width, height in pixels of the font, downwards
layout(location = 2) in vec2 first; // of the text in the picture of letters
layout(location = 3) in vec4 tint;
out vec2 texel;
flat out vec4 shade;
void main() {
  vec2 c = corner(), off = (box.xy + c * box.zw) * scale;
  gl_Position = place(pixel(at) + vec2(off.x, -off.y));
  texel = first + c * box.zw;
  shade = tint;
}
