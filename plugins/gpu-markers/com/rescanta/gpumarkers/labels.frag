#version 330
uniform sampler2D letters;  // text, shadow
uniform vec2 size;
uniform float scale;
in vec2 texel;
flat in vec4 shade;
out vec4 color;
//COLORBLIND
void main() {
  // What of this pixel each letter pixel covers: sharp at every size, and no jumps when it moves
  vec2 t = texel - 0.5, f = clamp((fract(t) - 0.5) * max(scale, 1.0) + 0.5, 0.0, 1.0);
  vec2 cover = texture(letters, (floor(t) + 0.5 + f) / size).rg;
  float a = cover.r + cover.g * (1.0 - cover.r);
  if (a == 0.0) discard;
  color = vec4(shade.rgb * cover.r / a, a * shade.a);
#ifdef COLORBLIND_MODE
  color.rgb = colorblind(color.rgb);
#endif
}
