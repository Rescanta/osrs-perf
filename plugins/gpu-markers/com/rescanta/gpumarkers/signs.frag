#version 330
// A picture of another plugin, or an arrow as a shape
uniform sampler2D letters;  // the pictures, colours multiplied by their opacity
uniform vec2 size;
in vec2 texel;              // far to the left of the pictures for an arrow, see Signs
flat in vec4 shade;
flat in float larger;       // pixels of the screen for one of the interface
out vec4 color;
//COLORBLIND

float segment(vec2 p, vec2 a, vec2 b) { vec2 d = b - a; return length(p - a - d * clamp(dot(p - a, d) / dot(d, d), 0.0, 1.0)); }

// Distances to the edge, below 0 inside. A bar down the middle, and a head pointing down
float bar(vec2 p, float half_, float top, float bottom) {
  vec2 q = vec2(abs(p.x) - half_, max(top - p.y, p.y - bottom));
  return length(max(q, 0.0)) + min(max(q.x, q.y), 0.0);
}
float head(vec2 p, float half_, float top, float tip) {
  p.x = abs(p.x);
  float d = min(segment(p, vec2(0, top), vec2(half_, top)), segment(p, vec2(half_, top), vec2(0, tip)));
  return p.y > top && p.x * (tip - top) < half_ * (tip - p.y) ? -d : d;
}
float covers(float d) { return clamp(0.5 - d * larger, 0.0, 1.0); }

void main() {
  if (texel.x < 0.0) {
    vec2 p = texel + vec2(4096, 0);
    float dark = covers(min(bar(p, 4.5, -17.5, 4.5), head(p, 11.0, -5.0, 10.0)));
    float light = covers(min(bar(p, 3.0, -16.0, 3.0), head(p, 9.0, -3.0, 8.0)));
    float a = max(dark, light);
    if (a == 0.0) discard;
    color = vec4(shade.rgb * light / a, a * shade.a);
  } else {
    // Enlarged without blur, as labels.frag
    vec2 step = clamp(abs(vec2(dFdx(gl_FragCoord.x), dFdy(gl_FragCoord.y))), 0.5, 1.0);
    vec2 t = texel - 0.5, f = clamp((fract(t) - 0.5) * max(vec2(larger) / step, vec2(1.0)) + 0.5, 0.0, 1.0);
    vec4 c = texture(letters, (floor(t) + 0.5 + f) / size);
    if (c.a == 0.0) discard;
    color = vec4(c.rgb / c.a, c.a * shade.a);
  }
#ifdef COLORBLIND_MODE
  color.rgb = colorblind(color.rgb);
#endif
}
