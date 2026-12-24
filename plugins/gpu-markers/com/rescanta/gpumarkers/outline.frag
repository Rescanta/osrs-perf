#version 330
uniform usampler2DMS mask;
uniform usampler2D summary;
uniform usampler2D coarse;
uniform int samples;
uniform vec2 places[8];  // of the samples in a pixel
flat in uint bits;   // inside is what has both
flat in uint bit16;  // single bit in summary/coarse
flat in vec4 shade;
flat in vec4 inner;
flat in vec2 look;
out vec4 color;
//COLORBLIND

void scanTile(ivec2 tile, ivec2 here, ivec2 pMin, ivec2 pMax, vec2 pos, uint allBit, inout float best2) {
  ivec2 base = tile << 2;
  ivec2 lo = max(base, pMin);
  ivec2 hi = min(base + 3, pMax);
  for (int py = lo.y; py <= hi.y; py++) {
    for (int px = lo.x; px <= hi.x; px++) {
      vec2 fo = vec2(px - here.x, py - here.y);
      vec2 d = max(max(fo - pos, pos - (fo + 1.0)), 0.0);
      if (dot(d, d) >= best2) continue;
      ivec2 p = ivec2(px, py);
      uint sp = texelFetch(summary, p, 0).r;
      if ((sp & bit16) == 0u) continue;
      if ((sp & allBit) != 0u) {
        for (int s = 0; s < samples; s++) {
          vec2 v = fo + places[s] - pos;
          best2 = min(best2, dot(v, v));
        }
      } else {
        for (int s = 0; s < samples; s++) {
          if ((texelFetch(mask, p, s).r & bits) == bits) {
            vec2 v = fo + places[s] - pos;
            best2 = min(best2, dot(v, v));
          }
        }
      }
    }
  }
}

void main() {
  ivec2 here = ivec2(gl_FragCoord.xy), size = textureSize(summary, 0);
  vec2 pos = fract(gl_FragCoord.xy);
  // 0.5 at NVIDIA 16x MSAA (2x2 supersampled), 1.0 at <=8x MSAA
  float step = clamp(abs(dFdx(gl_FragCoord.x)), 0.5, 1.0);
  uint allBit = bit16 << 16u;
  uint s0 = texelFetch(summary, here, 0).r;

  float covered = 0.0;
  int inside = 0, total = 1;
  if ((s0 & allBit) != 0u) {
    covered = 1.0;
    inside = 1;
  } else if ((s0 & bit16) != 0u) {
    total = 0;
    if (step < 0.75) {
      for (int s = 0; s < samples; s++) {
        if (all(lessThanEqual(abs(places[s] - pos), vec2(0.25)))) {
          total++;
          inside += (texelFetch(mask, here, s).r & bits) == bits ? 1 : 0;
        }
      }
    }
    if (total == 0) {
      total = samples;
      for (int s = 0; s < samples; s++) inside += (texelFetch(mask, here, s).r & bits) == bits ? 1 : 0;
    }
    covered = float(inside) / float(total);
  }
  float a = 0.0, b = inner.a * covered;

  if (inside < total && look.x > 0.0) {
    // The nearest interior MSAA sample sits ~0.12 px behind the true silhouette edge
    const float INSET = 0.12;
    float outer = look.x + 0.5 * step;
    float far = outer + INSET;
    int reach = int(ceil(far + 0.5));
    float best2 = far * far;

    ivec2 pMin = max(here - reach, ivec2(0));
    ivec2 pMax = min(here + reach, size - 1);
    ivec2 c0 = pMin >> 2;
    ivec2 c1 = pMax >> 2;
    ivec2 hc = here >> 2;

    // Probe own 4x4 tile first to tighten best2 immediately before checking neighbor tiles
    if ((texelFetch(coarse, hc, 0).r & bit16) != 0u) {
      scanTile(hc, here, pMin, pMax, pos, allBit, best2);
    }
    for (int cy = c0.y; cy <= c1.y; cy++) {
      for (int cx = c0.x; cx <= c1.x; cx++) {
        ivec2 tile = ivec2(cx, cy);
        if (tile == hc) continue;
        vec2 t0 = vec2(tile << 2) - vec2(here);
        vec2 td = max(max(t0 - pos, pos - (t0 + 4.0)), 0.0);
        if (dot(td, td) >= best2) continue;
        if ((texelFetch(coarse, tile, 0).r & bit16) == 0u) continue;
        scanTile(tile, here, pMin, pMax, pos, allBit, best2);
      }
    }
    if (best2 < far * far) {
      float best = sqrt(best2);
      a = shade.a * clamp((outer - max(0.0, best - INSET)) / max(step, look.y), 0.0, 1.0) * (1.0 - covered);
    }
  }
  if (a + b == 0.0) discard;
  color = vec4((shade.rgb * a + inner.rgb * b) / (a + b), a + b);
#ifdef COLORBLIND_MODE
  color.rgb = colorblind(color.rgb);
#endif
}
