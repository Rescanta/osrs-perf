#version 330
//MAP
uniform sampler2D letters;  // text, shadow
in vec2 texel;
flat in vec4 shade;
void main() {
  vec2 t = texel - .5, f = clamp((fract(t) - .5) * max(scale, 1) + .5, 0, 1);
  vec2 cover = texture(letters, (floor(t) + .5 + f) / textureSize(letters, 0)).rg;
  show(vec4(shade.rgb * cover.r, cover.r + cover.g * (1 - cover.r)));
}
