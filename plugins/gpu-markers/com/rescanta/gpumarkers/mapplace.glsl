vec2 pixel(vec2 at) { return middle + turn * (at - focus); }
vec4 place(vec2 p) { return vec4(p / size * 2 - 1, 0, 1); }
vec2 corner() { return vec2(gl_VertexID & 1, gl_VertexID >> 1); }
