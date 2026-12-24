#version 330
// Per-character bounding box for summary/coarse passes, snapped outward to 4x4 tile boundaries.
//CAMERA
uniform vec3 low[16];
uniform vec3 high[16];
uniform vec2 maskSize;
uniform vec2 targetSize;
uniform float div;

void main() {
  int n = gl_InstanceID;
  vec4 q[8];
  for (int i = 0; i < 8; i++) q[i] = at(mix(low[n], high[n], vec3(i & 1, i >> 1 & 1, i >> 2)));
  vec2 from = vec2(1e9), to = vec2(-1e9);
  for (int i = 0; i < 8; i++) {
    if (q[i].w >= NEAR) {
      vec2 p = pixel(q[i]);
      from = min(from, p);
      to = max(to, p);
    }
    for (int k = 1; k < 8; k <<= 1) {
      vec4 a = q[i], b = q[i ^ k];
      if (a.w < NEAR && b.w > NEAR) {
        vec2 p = pixel(mix(a, b, (NEAR - a.w) / (b.w - a.w)));
        from = min(from, p);
        to = max(to, p);
      }
    }
  }
  if (from.x > to.x) {
    gl_Position = vec4(2, 2, 2, 1);
    return;
  }
  vec2 pMin = clamp(floor((from - 2.0 + maskSize * 0.5) / div) * div, vec2(0.0), maskSize);
  vec2 pMax = clamp(ceil((to + 2.0 + maskSize * 0.5) / div) * div, vec2(0.0), maskSize);
  vec2 tMin = pMin / div;
  vec2 tMax = min(ceil(pMax / div), targetSize);
  vec2 ndc = mix(tMin, tMax, vec2(gl_VertexID & 1, gl_VertexID >> 1)) / targetSize * 2.0 - 1.0;
  gl_Position = vec4(ndc, 0.0, 1.0);
}
