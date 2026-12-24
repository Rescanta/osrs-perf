uniform mat4 view;      // without the camera's place
uniform vec3 camera;
uniform vec2 halfSize;  // of the viewport, in pixels
uniform vec3 fog;       // distance, depth, map edge in chunks: as the GPU plugin's vert.glsl
uniform vec3 reach;     // x and z of the player, and how far around it marks show

const float NEAR = 50.0;

vec4 at(vec3 p) { return view * vec4(p - camera, 1); }
vec2 pixel(vec4 p) { return p.xy / p.w * halfSize; }

float clearness(vec3 p) {
  vec2 away = abs(p.xz - reach.xy);
  float shown = clamp((reach.z - max(away.x, away.y)) / 128.0, 0.0, 1.0);
  if (fog.y <= 0.0) return shown;
  float w = max((-fog.z * 8 + 1) * 128, camera.x - fog.x), e = min((104 + fog.z * 8 - 1) * 128, camera.x + fog.x);
  float s = max((-fog.z * 8 + 1) * 128, camera.z - fog.x), n = min((104 + fog.z * 8 - 1) * 128, camera.z + fog.x);
  float x = min(p.x - w, e - p.x), z = min(p.z - s, n - p.z);
  float near = min(x, z), far = max(x, z);
  return shown * clamp((near - 1.5 * 128 * max(0.0, (near + 2.25) / (far + 2.25))) / fog.y, 0.0, 1.0);
}
