#version 330
// One record is a tile's fill, or half a line: the part on one side of the line from a to b.
layout(location = 0) in vec3 a;
layout(location = 1) in vec3 b;
layout(location = 2) in vec3 atA;    // where the next line around a goes, on this side
layout(location = 3) in vec3 atB;
layout(location = 4) in vec3 width;  // this half: above 0 left of a to b, below 0 right, 0 a fill; the next lines' halves
layout(location = 5) in vec4 color;

//CAMERA
out vec4 shade;

#ifdef WATER
uniform sampler2D water;   // height of the water's surface by tile, very high where there is none
uniform int first;         // where scene tile 0 is in it
uniform int part;          // 0 everything, 1 what is not on water, 2 what is
const float NEARER = 1.004; // for the depth test: a little nearer than it is, so that the water it lies on is behind it and a deck is not
#endif

const float SPIKE = 4.0;  // corners reach at most this many widths

vec4 cut(vec4 from, vec4 to) { return mix(from, to, (NEAR - from.w) / (to.w - from.w)); }
vec2 left(vec2 v) { return vec2(-v.y, v.x); }

// From the corner at p to where this half's outer edge meets that of the next line. The next line's half works out
// the same point, so the two touch and never overlap. d: along this line, away from p. n: to this half's side.
vec2 corner(vec4 p4, vec2 p, vec2 d, float len, vec2 n, float w, vec3 next, float nextWidth, float turn) {
  if (nextWidth < 0.0) return n * w;
  vec4 q = at(next);
  if (q.w < NEAR) {
    if (p4.w - q.w < 1e-3) return n * w;
    q = cut(q, p4);
  }
  vec2 m = pixel(q) - p;
  float nextLen = length(m);
  if (nextLen < 1e-3) return n * w;
  m /= nextLen;
  vec2 k = left(m) * turn;
  float s = dot(n, k), limit = SPIKE * max(w, nextWidth);
  vec2 o;
  if (s > 0.98) {
    // Straight on: no crossing to speak of
    o = (n + k) / (1.0 + s) * (w + nextWidth) * 0.5;
  } else if (s < -0.9999) {
    // Folded onto each other
    return vec2(0);
  } else {
    o = ((w - nextWidth * s) * n + (nextWidth - w * s) * k) / (1.0 - s * s);
  }
  float reach = length(o), along = dot(o, d), nextAlong = dot(o, m), scale = 1.0;
  if (reach > limit) scale = limit / reach;
  if (along * scale > len * 0.5) scale = len * 0.5 / along;
  if (nextAlong * scale > nextLen * 0.5) scale = nextLen * 0.5 / nextAlong;
  return o * scale;
}

#ifdef WATER
// A line is made wider on the screen, so its edge is over another place of the water than the line itself: how deep that is
// there. y: height of the water, end: of the line, n: on the screen from -1 to 1.
float depth(vec4 end, float y, vec2 n, bool flat_) {
  float below = y - camera.y;
  if (!flat_ || abs(below) < 1.0) return end.z / end.w;
  vec3 right = vec3(view[0][0], view[1][0], view[2][0]), up = vec3(view[0][1], view[1][1], view[2][1]);
  float near = (n.x * right.y / dot(right, right) + n.y * up.y / dot(up, up) + view[1][3]) / below;
  // Beyond the horizon or in front of the screen, there is no water
  return end.z * clamp(near, 0.5 / end.w, 2.0 / end.w);
}

bool wanted() {
  if (part == 0) return true;
  vec3 m;
  if (width.x == 0.0) {
    m = (a + b + atA + atB) / 4.0;
  } else {
    // A line between two tiles: each half belongs to the tile it lies on
    m = (a + b) / 2.0;
    vec2 d = b.xz - a.xz;
    if (dot(d, d) > 0.0) m.xz += left(normalize(d)) * sign(width.x) * 8.0;
  }
  ivec2 t = ivec2(floor(m.xz / 128.0)) + first, size = textureSize(water, 0);
  bool wet = all(greaterThanEqual(t, ivec2(0))) && all(lessThan(t, size)) && abs(texelFetch(water, t, 0).r - m.y) < 64.0;
  return wet == (part == 2);
}
#endif

void main() {
#ifdef WATER
  if (!wanted()) {
    gl_Position = vec4(2, 2, 2, 1);
    shade = vec4(0);
    return;
  }
#endif
  const int FILL[6] = int[](0, 1, 2, 3, 2, 1);
  const int HALF[6] = int[](0, 1, 3, 0, 3, 2);

  if (width.x == 0.0) {
    int i = FILL[gl_VertexID];
    vec3 p = i == 0 ? a : i == 1 ? b : i == 2 ? atA : atB;
    vec4 q = at(p);
    gl_Position = vec4(q.xy, q.w * 0.5, q.w);
#ifdef WATER
    if (part == 2) gl_Position.z = q.z * NEARER;
#endif
    shade = vec4(color.rgb, color.a * clearness(p));
    return;
  }

  gl_Position = vec4(2, 2, 2, 1);
  shade = vec4(0);
  vec4 a4 = at(a), b4 = at(b);
  bool noA = a4.w < NEAR, noB = b4.w < NEAR;
  if (noA && noB) return;
  if (noA) a4 = cut(a4, b4);
  if (noB) b4 = cut(b4, a4);
  vec2 pa = pixel(a4), pb = pixel(b4), d = pb - pa;
  float len = length(d);
  if (len < 1e-3) return;
  d /= len;

  int i = HALF[gl_VertexID];
  bool isA = (i & 1) == 0;
  vec2 p = isA ? pa : pb;
  if (i > 1) {
    float side = sign(width.x), w = abs(width.x);
    vec2 n = left(d) * side;
    p += isA ? corner(a4, pa, d, len, n, w, atA, noA ? -1.0 : width.y, -side)
             : corner(b4, pb, -d, len, n, w, atB, noB ? -1.0 : width.z, side);
  }
  // Flat, so that the width is exact
  gl_Position = vec4(p / halfSize, 0.5, 1);
#ifdef WATER
  vec4 end = isA ? a4 : b4;
  if (part == 2) gl_Position.z = depth(end, isA ? a.y : b.y, p / halfSize, a.y == b.y) * NEARER;
#endif
  shade = vec4(color.rgb, color.a * clearness(isA ? a : b));
}
