#version 330
uniform sampler2D letters;  // text, shadow
uniform vec2 size;
in vec2 texel;
flat in vec4 shade;
flat in float larger;  // pixels of the screen for one of the font
out vec4 color;
//COLORBLIND
void main() {
  // Subpixel spacing: 0.5 at NVIDIA 16x MSAA (2x2 supersampled), 1.0 at <=8x MSAA.
  // Scaling the box filter per subpixel avoids 1.5x double-blurring at 16x MSAA while keeping smooth motion.
  vec2 step = clamp(abs(vec2(dFdx(gl_FragCoord.x), dFdy(gl_FragCoord.y))), 0.5, 1.0);
  vec2 t = texel - 0.5, f = clamp((fract(t) - 0.5) * max(vec2(larger) / step, vec2(1.0)) + 0.5, 0.0, 1.0);
  vec2 cover = texture(letters, (floor(t) + 0.5 + f) / size).rg;
  float a = cover.r + cover.g * (1.0 - cover.r);
  if (a == 0.0) discard;
  color = vec4(shade.rgb * cover.r / a, a * shade.a);
#ifdef COLORBLIND_MODE
  color.rgb = colorblind(color.rgb);
#endif
}
