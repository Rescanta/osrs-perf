#version 330
uniform usampler2D summary;
out uint coarse;

void main() {
  ivec2 base = ivec2(gl_FragCoord.xy) << 2;
  ivec2 lim = textureSize(summary, 0);
  uint any16 = 0u;
  for (int dy = 0; dy < 4; dy++) {
    int y = base.y + dy;
    if (y >= lim.y) break;
    for (int dx = 0; dx < 4; dx++) {
      int x = base.x + dx;
      if (x >= lim.x) break;
      any16 |= texelFetch(summary, ivec2(x, y), 0).r;
    }
  }
  coarse = any16 & 0xffffu;
}
