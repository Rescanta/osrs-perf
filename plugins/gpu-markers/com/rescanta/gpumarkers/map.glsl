// The view, for all parts of the minimap
uniform vec4 view[4];
// From tiles of the scene to pixels, upwards: middle + turn * (tile - focus). Pixels are counted from the lower left of the map
#define turn mat2(view[0].xy, view[0].zw)
#define focus view[1].xy
#define middle view[1].zw
#define size view[2].xy
#define scale view[2].z   // pixels for one of the interface
#define tile view[2].w    // and for one tile
#define round view[3]     // middle in the framebuffer, radius, and how much higher than wide a pixel of the interface is
