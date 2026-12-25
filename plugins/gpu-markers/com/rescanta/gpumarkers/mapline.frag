#version 330
//MAP
uniform vec3 wide;
in vec2 along;
flat in float far;
flat in vec4 color;
void main() {
  float d = length(vec2(along.x - clamp(along.x, 0, far), along.y)), w = wide.x / 2;
  // Wide ones a little darker towards their sides
  vec4 c = wide.z > 0 ? vec4(.03, .03, .04, wide.z * color.a) : vec4(color.rgb * (wide.x > 1.8 ? 1 - .06 * smoothstep(0, w, d) : 1), color.a);
  show(vec4(c.rgb, 1) * c.a * clamp(w + (wide.z > 0 ? wide.y : 0) + .5 - d, 0, 1));
}
