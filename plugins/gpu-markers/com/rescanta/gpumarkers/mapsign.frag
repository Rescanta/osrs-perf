#version 330
//MAP
// The flag of the destination, the yellow arrow, the white one and Quest Helper's, as shapes: distances to their edges, below 0 inside
in vec2 p;
flat in float arrow;
flat in vec4 color;

float segment(vec2 p, vec2 a, vec2 b) { vec2 d = b - a; return length(p - a - d * clamp(dot(p - a, d) / dot(d, d), 0, 1)); }

float triangle(vec2 p, vec2 a, vec2 b, vec2 c) {
  vec3 side = vec3(dot(p - a, vec2(a.y - b.y, b.x - a.x)), dot(p - b, vec2(b.y - c.y, c.x - b.x)), dot(p - c, vec2(c.y - a.y, a.x - c.x)));
  float d = min(segment(p, a, b), min(segment(p, b, c), segment(p, c, a)));
  return all(greaterThan(side, vec3(0))) ? -d : d;
}

float bar(vec2 p, float from, float to, float wide) {
  vec2 q = vec2(max(from - p.x, p.x - to), abs(p.y) - wide);
  return length(max(q, 0)) + min(max(q.x, q.y), 0);
}

float covers(float d) { return clamp(.5 - d * max(scale, .5), 0, 1); }
void over(inout vec4 below, vec3 color, float a) { below = vec4(color, 1) * a + below * (1 - a); }

void main() {
  vec4 c = vec4(0);
  if (arrow > 2) {
    over(c, vec3(0), covers(min(bar(p, -21, -5, 3), triangle(p, vec2(0), vec2(-11, 8), vec2(-11, -8)))));
    over(c, color.rgb, covers(min(bar(p, -19.5, -6.5, 1.5), triangle(p, vec2(-2, 0), vec2(-9, 6), vec2(-9, -6)))));
    c *= color.a;
  } else if (arrow > 1) {
    vec2 q = abs(p - vec2(-6.6, 0)) - vec2(2.6, .55);
    float d = min(triangle(p, vec2(-.9, 0), vec2(-4.7, 3.6), vec2(-4.7, -3.6)), length(max(q, 0)) + min(max(q.x, q.y), 0));
    over(c, vec3(.02), .96 * covers(d - .9));
    over(c, vec3(1), covers(d));
  } else if (arrow > 0) {
    vec2 q = abs(p - vec2(-7.6, 0)) - vec2(2.8, 1.75);
    float d = min(triangle(p, vec2(0), vec2(-5.4, 4.3), vec2(-5.4, -4.3)), length(max(q, 0)) + min(max(q.x, q.y), 0));
    over(c, vec3(.04, .03, .01), .96 * covers(d - .85));
    over(c, mix(vec3(.92, .66, .02), vec3(1, .96, .16), .65 * smoothstep(3., 0., abs(p.y)) + .35 * smoothstep(-10., -1., p.x)), covers(d));
  } else {
    // Its cloth to the left of the pole, like the game's
    float x = clamp(-p.x / 7.5, 0, 1), y = p.y - .35 * sin(x * 3.14159);
    float pole = min(segment(p, vec2(0, .2), vec2(0, 10.7)) - .42, length(p - vec2(0, 11.1)) - .68);
    float cloth = triangle(vec2(p.x, y), vec2(-.3, 10.6), vec2(-7.5, 8), vec2(-.3, 5.2));
    over(c, vec3(0), .38 * clamp(1 - length((p - vec2(.3, -.1)) / vec2(2, .9)), 0, 1));
    over(c, vec3(.03, .02, .02), .94 * covers(min(pole, cloth) - .65));
    over(c, mix(vec3(.76, .07, .06), vec3(1, .19, .14), .72 * smoothstep(5.2, 10.4, y) + .28 * (.5 + .5 * cos(x * 5))), covers(cloth));
    over(c, p.y > 10.65 ? vec3(.92, .78, .28) : mix(vec3(.45, .32, .19), vec3(.72, .57, .38), smoothstep(-.4, .4, -p.x)), covers(pole));
  }
  show(c);
}
