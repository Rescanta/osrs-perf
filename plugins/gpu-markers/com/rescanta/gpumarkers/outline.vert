#version 330
// A rectangle around one character and its line.
//CAMERA
uniform vec3 low[16];    // the box the character is in
uniform vec3 high[16];
uniform vec4 colors[16];
uniform vec4 fills[16];
uniform vec2 looks[16];  // width, and how much of it fades out

flat out uint bits;
flat out uint bit16;
flat out vec4 shade;
flat out vec4 inner;
flat out vec2 look;

void main() {
  int n = gl_InstanceID;
  bits = 0x10001u << uint(n);
  bit16 = 1u << uint(n);
  shade = colors[n];
  inner = fills[n];
  look = looks[n];
  vec4 q[8];
  for (int i = 0; i < 8; i++) q[i] = at(mix(low[n], high[n], vec3(i & 1, i >> 1 & 1, i >> 2)));
  vec2 from = vec2(1e9), to = vec2(-1e9);
  for (int i = 0; i < 8; i++) {
    if (q[i].w >= NEAR) {
      vec2 p = pixel(q[i]);
      from = min(from, p);
      to = max(to, p);
    }
    // Where an edge of the box comes out in front of the camera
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
    // All of it is behind the camera
    gl_Position = vec4(2, 2, 2, 1);
    return;
  }
  from = clamp(from - look.x - 2.0, -halfSize, halfSize);
  to = clamp(to + look.x + 2.0, -halfSize, halfSize);
  gl_Position = vec4(mix(from, to, vec2(gl_VertexID & 1, gl_VertexID >> 1)) / halfSize, 0.5, 1);
}
