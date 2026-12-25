#version 330
//MAP
out vec2 at;
void main() {
  vec2 p = corner() * size;
  at = focus + inverse(turn) * (p - middle);
  gl_Position = place(p);
}
