#version 330
// One record is a text, however far away the same size on the screen.
layout(location = 0) in vec3 place;   // the middle of its baseline, in the world
layout(location = 1) in vec4 box;     // around that point: left, top, width, height in pixels of the font, downwards
layout(location = 2) in vec2 corner;  // of the text in the picture of letters
layout(location = 3) in float size;   // 1 is that of the font
layout(location = 4) in vec4 color;

//CAMERA
uniform float scale;    // pixels of the screen for one of the font

out vec2 texel;
flat out vec4 shade;
flat out float larger;

void main() {
  vec4 q = at(place);
  gl_Position = vec4(2, 2, 2, 1);
  texel = vec2(0);
  larger = scale * size;
  shade = vec4(color.rgb, color.a * clearness(place));
  if (q.w < NEAR || shade.a == 0.0) return;
  vec2 c = vec2(gl_VertexID & 1, gl_VertexID >> 1), off = (box.xy + c * box.zw) * larger;
  gl_Position = vec4((pixel(q) + vec2(off.x, -off.y)) / halfSize, 0.5, 1);
  texel = corner + c * box.zw;
}
