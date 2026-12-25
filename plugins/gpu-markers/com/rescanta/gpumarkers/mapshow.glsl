out vec4 result;
//COLORBLIND
// Colour multiplied by opacity. Only inside the round frame, which covers the edge and throws a little shade
void show(vec4 c) {
  vec2 away = (gl_FragCoord.xy - round.xy) / vec2(1, round.w);
  if (c.a <= 0 || length(away) > round.z) discard;
#ifdef COLORBLIND_MODE
  c.rgb = colorblind(c.rgb / c.a) * c.a;
#endif
  float r = round.z / scale - 2.0;
  vec2 near = clamp((vec2(length(away), length(away + vec2(-1.1, 1.1) * scale)) / scale - vec2(r - 5.6, r - 4.9)) / vec2(4.6, 3.9), 0, 1);
  result = vec4(c.rgb * (1 - .14 * near.x * near.x - .1 * near.y * near.y), c.a);
}
