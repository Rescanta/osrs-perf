#version 330
uniform usampler2DMS mask;
uniform int samples;
uniform vec2 places[8];  // of the samples in a pixel
flat in uint bits;   // inside is what has both
flat in vec4 shade;
flat in vec4 inner;
flat in vec2 look;
out vec4 color;
//COLORBLIND
void main() {
  ivec2 here = ivec2(gl_FragCoord.xy), size = textureSize(mask);
  int inside = 0;
  for (int s = 0; s < samples; s++) inside += (texelFetch(mask, here, s).r & bits) == bits ? 1 : 0;
  float covered = float(inside) / float(samples), a = 0.0, b = inner.a * covered;

  if (inside < samples && look.x > 0.0) {
    // How far it is to the character
    float far = look.x + 0.5, best = far;
    int reach = int(ceil(far)), jump = max(1, reach / 8);
    for (int y = -reach; y <= reach; y += jump) {
      for (int x = -reach; x <= reach; x += jump) {
        vec2 o = vec2(x, y);
        ivec2 p = here + ivec2(x, y);
        if (length(max(abs(o) - 0.5, 0.0)) >= best || any(lessThan(p, ivec2(0))) || any(greaterThanEqual(p, size))) continue;
        for (int s = 0; s < samples; s++) {
          if ((texelFetch(mask, p, s).r & bits) == bits) best = min(best, length(o + places[s] - 0.5));
        }
      }
    }
    a = shade.a * clamp((far - best) / max(1.0, look.y), 0.0, 1.0) * (1.0 - covered);
  }
  if (a + b == 0.0) discard;
  color = vec4((shade.rgb * a + inner.rgb * b) / (a + b), a + b);
#ifdef COLORBLIND_MODE
  color.rgb = colorblind(color.rgb);
#endif
}
