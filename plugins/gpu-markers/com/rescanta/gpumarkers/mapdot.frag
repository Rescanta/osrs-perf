#version 330
//MAP
// A bead lit from the upper left. The dark edge keeps each of many readable
in vec2 away;
flat in vec4 color;
flat in float r;

float from(vec2 p) {
  if (r >= 0) return length(p) - r;
  vec2 q = abs(p) + r + .28 * scale;
  return length(max(q, 0)) + min(max(q.x, q.y), 0) - .28 * scale;
}

void main() {
  float d = from(away), body = clamp(.45 - d, 0, 1);
  float ring = clamp((r < 0 ? .72 : .62) * scale + .45 - d, 0, 1), drop = clamp(.4 * scale + .45 - from(away + vec2(0, .5 * scale)), 0, 1);
  vec2 n = away / max(abs(r), 1e-4);
  vec3 c = r < 0 ? color.rgb * mix(.9, 1., smoothstep(-1., 1., n.y - n.x * .35))
    : mix(color.rgb * mix(.68, 1., smoothstep(-.95, .65, n.y - n.x * .45)), vec3(1), .24 * smoothstep(.55, 0., length(n - vec2(-.3, .36))));
  show(vec4(c, 1) * body + vec4(.03, .03, .04, 1) * max(ring * .9, drop * .7) * (1 - body));
}
