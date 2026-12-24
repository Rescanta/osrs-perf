#version 330
uniform usampler2DMS mask;
uniform int samples;
out uint summary;

void main() {
  ivec2 p = ivec2(gl_FragCoord.xy);
  uint anyIn = 0u, allIn = 0xffffu;
  for (int s = 0; s < samples; s++) {
    uint v = texelFetch(mask, p, s).r;
    uint in16 = v & (v >> 16u);
    anyIn |= in16;
    allIn &= in16;
  }
  summary = anyIn | (allIn << 16u);
}
