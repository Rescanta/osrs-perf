#version 330
//MAP
// The game's fade of the whole screen, as the GPU plugin lays it over the scene
uniform vec4 colour;
void main() {
  result = colour;
#ifdef COLORBLIND_MODE
  result.rgb = colorblind(result.rgb);
#endif
}
