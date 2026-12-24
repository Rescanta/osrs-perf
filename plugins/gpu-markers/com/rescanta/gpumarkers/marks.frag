#version 330
in vec4 shade;
out vec4 color;
//COLORBLIND
void main() {
  color = shade;
#ifdef COLORBLIND_MODE
  color.rgb = colorblind(color.rgb);
#endif
}
