#version 330
//MAP
// The ground has one colour a tile. Smoothed over the neighbours (B-spline), so that neither squares nor diamonds show
uniform sampler2D colors;
uniform vec2 first;
in vec2 at;

void main() {
  vec2 p = at - first, i = floor(p - .5), f = p - .5 - i, s = 1. / textureSize(colors, 0);
  vec2 a = (1 - f) * (1 - f) * (1 - f) / 6, b = (4 - 6 * f * f + 3 * f * f * f) / 6, d = f * f * f / 6, c = 1 - a - b - d;
  // Four samples between texels instead of sixteen
  vec2 g0 = a + b, g1 = c + d, h0 = (i - .5 + b / g0) * s, h1 = (i + 1.5 + d / g1) * s;
  vec3 color = g0.y * (g0.x * texture(colors, h0).rgb + g1.x * texture(colors, vec2(h1.x, h0.y)).rgb)
    + g1.y * (g0.x * texture(colors, vec2(h0.x, h1.y)).rgb + g1.x * texture(colors, h1).rgb);
  show(vec4(color, 1));
}
