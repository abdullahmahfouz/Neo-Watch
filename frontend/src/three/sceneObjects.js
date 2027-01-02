import * as THREE from 'three'
import { mergeVertices } from 'three/examples/jsm/utils/BufferGeometryUtils.js'

// Deterministic PRNG so a given asteroid always gets the same rocky shape,
// starfield, and marker position instead of reshuffling every re-render.
export function mulberry32(seed) {
  let s = seed >>> 0
  return () => {
    s = (s + 0x6d2b79f5) >>> 0
    let t = s
    t = Math.imul(t ^ (t >>> 15), t | 1)
    t ^= t + Math.imul(t ^ (t >>> 7), t | 61)
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296
  }
}

export function hashSeed(id) {
  let x = Number(id) | 0
  x = Math.imul(x ^ (x >>> 16), 0x45d9f3b)
  x = Math.imul(x ^ (x >>> 16), 0x45d9f3b)
  x = x ^ (x >>> 16)
  return Math.abs(x) || 1
}

function smoothstep(min, max, value) {
  const t = clamp((value - min) / (max - min), 0, 1)
  return t * t * (3 - 2 * t)
}

function latticeHash(x, y, z, seed) {
  let h = Math.imul(x, 374761393) ^ Math.imul(y, 668265263) ^ Math.imul(z, 2147483647) ^ seed
  h = Math.imul(h ^ (h >>> 13), 1274126177)
  return ((h ^ (h >>> 16)) >>> 0) / 4294967296
}

// Trilinear value noise in [0, 1]. It depends only on position, so vertices
// that share a position always move together and a mesh can't tear.
function noise3(x, y, z, seed) {
  const xi = Math.floor(x)
  const yi = Math.floor(y)
  const zi = Math.floor(z)
  const fade = (t) => t * t * (3 - 2 * t)
  const u = fade(x - xi)
  const v = fade(y - yi)
  const w = fade(z - zi)
  const mix = (a, b, t) => a + (b - a) * t
  const edge = (dy, dz) =>
    mix(latticeHash(xi, yi + dy, zi + dz, seed), latticeHash(xi + 1, yi + dy, zi + dz, seed), u)
  return mix(mix(edge(0, 0), edge(1, 0), v), mix(edge(0, 1), edge(1, 1), v), w)
}

function fbm(x, y, z, octaves, seed) {
  let sum = 0
  let amplitude = 0.5
  let total = 0
  for (let i = 0; i < octaves; i++) {
    sum += noise3(x, y, z, seed + i * 101) * amplitude
    total += amplitude
    amplitude *= 0.5
    x *= 2.03
    y *= 2.03
    z *= 2.03
  }
  return sum / total
}

function randomDirection(rand) {
  const y = rand() * 2 - 1
  const angle = rand() * Math.PI * 2
  const r = Math.sqrt(1 - y * y)
  return new THREE.Vector3(Math.cos(angle) * r, y, Math.sin(angle) * r)
}

const icosphereCache = new Map()

// Three's icosahedron gives every triangle its own copy of each corner.
// Welding them first is what allows smooth normals across the surface.
function getIcosphere(detail) {
  if (!icosphereCache.has(detail)) {
    const raw = new THREE.IcosahedronGeometry(1, detail)
    raw.deleteAttribute('uv')
    raw.deleteAttribute('normal')
    icosphereCache.set(detail, mergeVertices(raw, 1e-5))
    raw.dispose()
  }
  return icosphereCache.get(detail)
}

// A solid, cratered rock of roughly unit radius: a stretched sphere with
// broad lumps, finer roughness, and bowl-shaped craters with raised rims.
// The same seed gives the same rock at any `detail`, so a selected asteroid
// can swap to a denser mesh without changing shape.
export function buildAsteroidGeometry(seed, detail) {
  const geometry = getIcosphere(detail).clone()
  const rand = mulberry32(seed)
  const stretch = new THREE.Vector3(1.12, 0.78 + rand() * 0.18, 0.72 + rand() * 0.2)
  const craters = Array.from({ length: 16 }, () => {
    const size = 0.12 + Math.pow(rand(), 2.2) * 0.42
    return { direction: randomDirection(rand), size, depth: size * (0.22 + rand() * 0.16) }
  })

  const position = geometry.attributes.position
  const shade = new Float32Array(position.count * 3)
  const point = new THREE.Vector3()

  for (let i = 0; i < position.count; i++) {
    point.fromBufferAttribute(position, i).normalize()
    let height = 1
    height += (fbm(point.x * 1.3 + 7, point.y * 1.3, point.z * 1.3, 3, seed) - 0.5) * 0.75
    height += (fbm(point.x * 5, point.y * 5, point.z * 5, 3, seed + 991) - 0.5) * 0.12

    let tone = 1
    for (const { direction, size, depth } of craters) {
      const d = Math.acos(clamp(point.dot(direction), -1, 1)) / size
      if (d > 1.5) continue
      const bowl = 1 - smoothstep(0, 1, d)
      const rim = Math.exp(-Math.pow((d - 1) / 0.2, 2))
      height += rim * depth * 0.3 - bowl * depth
      tone += rim * 0.12 - bowl * 0.24
    }

    point.multiplyScalar(height).multiply(stretch)
    position.setXYZ(i, point.x, point.y, point.z)
    shade.fill(clamp(tone, 0.55, 1.2), i * 3, i * 3 + 3)
  }

  geometry.setAttribute('color', new THREE.BufferAttribute(shade, 3))
  geometry.computeVertexNormals()
  geometry.computeBoundingSphere()
  return geometry
}

// Standard lighting plus procedural grain: fine bumps and mottling computed
// per pixel, so a rock still has surface texture in close-up.
export function buildRockMaterial(color) {
  const material = new THREE.MeshStandardMaterial({
    color,
    roughness: 0.96,
    metalness: 0,
    vertexColors: true,
  })
  material.onBeforeCompile = (shader) => {
    shader.vertexShader = shader.vertexShader
      .replace('#include <common>', '#include <common>\nvarying vec3 vRock;')
      .replace('#include <begin_vertex>', '#include <begin_vertex>\nvRock = position;')
    shader.fragmentShader = shader.fragmentShader
      .replace(
        '#include <common>',
        `#include <common>
        varying vec3 vRock;
        uniform mat3 normalMatrix;
        float rockHash(vec3 p) {
          p = fract(p * 0.3183099 + 0.1);
          p *= 17.0;
          return fract(p.x * p.y * p.z * (p.x + p.y + p.z));
        }
        float rockNoise(vec3 p) {
          vec3 i = floor(p);
          vec3 f = fract(p);
          f = f * f * (3.0 - 2.0 * f);
          return mix(
            mix(mix(rockHash(i), rockHash(i + vec3(1, 0, 0)), f.x),
                mix(rockHash(i + vec3(0, 1, 0)), rockHash(i + vec3(1, 1, 0)), f.x), f.y),
            mix(mix(rockHash(i + vec3(0, 0, 1)), rockHash(i + vec3(1, 0, 1)), f.x),
                mix(rockHash(i + vec3(0, 1, 1)), rockHash(i + vec3(1, 1, 1)), f.x), f.y),
            f.z);
        }
        float rockGrain(vec3 p) {
          return rockNoise(p * 9.0) * 0.55 + rockNoise(p * 21.0) * 0.3 + rockNoise(p * 47.0) * 0.15;
        }`,
      )
      .replace(
        '#include <color_fragment>',
        `#include <color_fragment>
        // Fade the grain out once it is finer than a pixel, or distant rocks sparkle.
        float grainFade = 1.0 - smoothstep(0.015, 0.07, length(fwidth(vRock)));
        float grain = rockGrain(vRock);
        diffuseColor.rgb *= mix(0.98, mix(0.68, 1.28, grain), grainFade);`,
      )
      .replace(
        '#include <normal_fragment_maps>',
        `#include <normal_fragment_maps>
        const float e = 0.012;
        vec3 slope = vec3(
          rockGrain(vRock + vec3(e, 0, 0)) - grain,
          rockGrain(vRock + vec3(0, e, 0)) - grain,
          rockGrain(vRock + vec3(0, 0, e)) - grain) / e;
        slope = normalMatrix * slope * 0.085 * grainFade / length(normalMatrix[0]);
        normal = normalize(normal - (slope - dot(slope, normal) * normal));`,
      )
  }
  return material
}

// A thin ring that always faces the camera — the only thing that marks an
// asteroid as hazardous, so the rock itself can keep a natural colour.
export function buildRingSprite(color) {
  const size = 256
  const canvas = document.createElement('canvas')
  canvas.width = size
  canvas.height = size
  const ctx = canvas.getContext('2d')
  ctx.strokeStyle = color
  ctx.lineWidth = 7
  ctx.beginPath()
  ctx.arc(size / 2, size / 2, size / 2 - 8, 0, Math.PI * 2)
  ctx.stroke()
  const texture = new THREE.CanvasTexture(canvas)
  texture.colorSpace = THREE.SRGBColorSpace
  const sprite = new THREE.Sprite(
    new THREE.SpriteMaterial({ map: texture, transparent: true, depthWrite: false }),
  )
  sprite.raycast = () => {}
  return sprite
}

const LABEL_FONT = '"JetBrains Mono Variable", ui-monospace, monospace'

// Text drawn to a canvas and shown as a sprite, avoiding a 3D font pipeline
// for a few labels. Labels keep a constant size on screen however close the
// camera is; the scene sets that size with sizeLabel().
export function buildLabelSprite(text, { color = '#e8a33d', pixelSize = 12 } = {}) {
  const fontSize = 48
  const font = `600 ${fontSize}px ${LABEL_FONT}`
  const canvas = document.createElement('canvas')
  const texture = new THREE.CanvasTexture(canvas)
  texture.colorSpace = THREE.SRGBColorSpace
  const sprite = new THREE.Sprite(
    new THREE.SpriteMaterial({
      map: texture,
      transparent: true,
      depthWrite: false,
      depthTest: false,
      sizeAttenuation: false,
    }),
  )
  sprite.raycast = () => {}

  function draw() {
    const ctx = canvas.getContext('2d')
    ctx.font = font
    ctx.letterSpacing = '4px'
    canvas.width = Math.ceil(ctx.measureText(text).width) + 24
    canvas.height = fontSize * 1.5
    ctx.font = font // resizing a canvas resets its state
    ctx.letterSpacing = '4px'
    ctx.fillStyle = color
    ctx.textAlign = 'center'
    ctx.textBaseline = 'middle'
    ctx.fillText(text, canvas.width / 2, canvas.height / 2)
    texture.dispose()
    texture.needsUpdate = true
    sprite.userData.heightPx = pixelSize * 1.5
    sprite.userData.aspect = canvas.width / canvas.height
  }
  draw()
  // The web font may still be loading; redraw once it arrives instead of
  // leaving the label in the fallback face.
  if (!document.fonts.check(font)) document.fonts.load(font).then(draw, () => {})
  return sprite
}

export function sizeLabel(sprite, camera, viewportHeight) {
  const worldPerPixel = (2 * Math.tan(THREE.MathUtils.degToRad(camera.fov / 2))) / viewportHeight
  const height = sprite.userData.heightPx * worldPerPixel
  sprite.scale.set(height * sprite.userData.aspect, height, 1)
}

// Builds a fresnel-ish rim glow by layering progressively larger, dimmer,
// backside-rendered spheres around a body — a cheap stand-in for a real
// fresnel shader that keeps the whole scene on basic/standard materials.
// `spread` controls how far the glow layers extend past `radius` (a tight
// atmosphere for Earth, a much wider corona for the sun).
export function buildGlowHalo(radius, color, spread = 0.16) {
  const group = new THREE.Group()
  const layers = [
    { r: radius * (1 + spread * 0.15), opacity: 0.35 },
    { r: radius * (1 + spread * 0.5), opacity: 0.16 },
    { r: radius * (1 + spread), opacity: 0.06 },
  ]
  for (const { r, opacity } of layers) {
    const geometry = new THREE.SphereGeometry(r, 32, 32)
    const material = new THREE.MeshBasicMaterial({
      color,
      transparent: true,
      opacity,
      side: THREE.BackSide,
      depthWrite: false,
    })
    group.add(new THREE.Mesh(geometry, material))
  }
  return group
}

// The Milky Way's plane, shared by the painted glow and the star density.
const GALAXY_POLE = new THREE.Vector3(0.45, 0.8, -0.4).normalize()

// A faint Milky Way painted once onto a canvas: a noisy band with dark dust
// lanes. Noise is sampled by 3D direction, so the texture has no seam.
export function buildGalaxyBackdrop(radius, seed) {
  const width = 1024
  const height = 512
  const canvas = document.createElement('canvas')
  canvas.width = width
  canvas.height = height
  const ctx = canvas.getContext('2d')
  const image = ctx.createImageData(width, height)
  const rand = mulberry32(seed)

  for (let py = 0; py < height; py++) {
    const theta = (py / height) * Math.PI
    for (let px = 0; px < width; px++) {
      const phi = (px / width) * Math.PI * 2
      const x = -Math.cos(phi) * Math.sin(theta)
      const y = Math.cos(theta)
      const z = Math.sin(phi) * Math.sin(theta)
      const offset = x * GALAXY_POLE.x + y * GALAXY_POLE.y + z * GALAXY_POLE.z
      const i = (py * width + px) * 4
      let glow = 0
      let warmth = 0
      if (Math.abs(offset) < 0.6) {
        const cloud = fbm(x * 5, y * 5, z * 5, 6, seed)
        const dust = fbm(x * 9 + 9, y * 9, z * 9, 5, seed + 57)
        const band = Math.exp(-Math.pow((offset + (cloud - 0.5) * 0.16) / 0.17, 2))
        const core = Math.exp(-Math.pow(offset / 0.06, 2))
        glow = band * smoothstep(0.32, 0.72, cloud) * (1 - 0.8 * core * smoothstep(0.42, 0.62, dust))
        warmth = core
      }
      // A little random dither hides 8-bit banding in the near-black range.
      const dither = rand() * 1.5
      image.data[i] = 4 + glow * (40 + warmth * 20) + dither
      image.data[i + 1] = 5 + glow * (41 + warmth * 11) + dither
      image.data[i + 2] = 8 + glow * 50 + dither
      image.data[i + 3] = 255
    }
  }
  ctx.putImageData(image, 0, 0)

  const texture = new THREE.CanvasTexture(canvas)
  texture.colorSpace = THREE.SRGBColorSpace
  return new THREE.Mesh(
    new THREE.SphereGeometry(radius, 48, 32),
    new THREE.MeshBasicMaterial({ map: texture, side: THREE.BackSide, depthWrite: false }),
  )
}

// Round, pixel-sized stars of varied brightness and colour. Fixed pixel sizes
// keep them sharp; world-sized points blurred into blobs near the camera.
export function buildStars(count, radius, seed, pixelRatio) {
  const rand = mulberry32(seed)
  const positions = new Float32Array(count * 3)
  const colors = new Float32Array(count * 3)
  const sizes = new Float32Array(count)
  const palette = ['#ffffff', '#cfdcff', '#fff1dc', '#ffdcb8'].map((c) => new THREE.Color(c))

  for (let i = 0; i < count; i++) {
    const direction = randomDirection(rand)
    if (i % 2 === 0) {
      // Pull half of the stars toward the galactic plane.
      direction.addScaledVector(GALAXY_POLE, -direction.dot(GALAXY_POLE) * (0.7 + rand() * 0.3))
      direction.normalize()
    }
    direction.multiplyScalar(radius).toArray(positions, i * 3)
    const magnitude = Math.pow(rand(), 7)
    sizes[i] = (1.1 + magnitude * 2.4) * pixelRatio
    palette[Math.floor(rand() * palette.length)]
      .clone()
      .multiplyScalar(0.16 + rand() * 0.3 + magnitude * 0.9)
      .toArray(colors, i * 3)
  }

  const geometry = new THREE.BufferGeometry()
  geometry.setAttribute('position', new THREE.BufferAttribute(positions, 3))
  geometry.setAttribute('color', new THREE.BufferAttribute(colors, 3))
  geometry.setAttribute('size', new THREE.BufferAttribute(sizes, 1))
  const material = new THREE.ShaderMaterial({
    vertexShader: `
      attribute vec3 color;
      attribute float size;
      varying vec3 vColor;
      void main() {
        vColor = color;
        gl_PointSize = size;
        gl_Position = projectionMatrix * modelViewMatrix * vec4(position, 1.0);
      }
    `,
    fragmentShader: `
      varying vec3 vColor;
      void main() {
        float d = length(gl_PointCoord - 0.5) * 2.0;
        gl_FragColor = vec4(vColor * (1.0 - smoothstep(0.35, 1.0, d)), 1.0);
      }
    `,
    transparent: true,
    depthWrite: false,
    blending: THREE.AdditiveBlending,
  })
  return new THREE.Points(geometry, material)
}

// The thin shell of air beyond the planet's edge. For each pixel it finds how
// close the line of sight passes to the planet and fades exponentially with
// that height, brighter on the sunlit side. `sunDirectionView` is shared with
// the Earth shader, so both stay in step.
export function buildAtmosphere(radius, sunDirectionView) {
  const material = new THREE.ShaderMaterial({
    uniforms: { planetRadius: { value: radius }, sunDirectionView },
    vertexShader: `
      varying vec3 vPosition;
      varying vec3 vCenter;
      void main() {
        vec4 mvPosition = modelViewMatrix * vec4(position, 1.0);
        vPosition = mvPosition.xyz;
        vCenter = (modelViewMatrix * vec4(0.0, 0.0, 0.0, 1.0)).xyz;
        gl_Position = projectionMatrix * mvPosition;
      }
    `,
    fragmentShader: `
      uniform float planetRadius;
      uniform vec3 sunDirectionView;
      varying vec3 vPosition;
      varying vec3 vCenter;
      void main() {
        vec3 ray = normalize(vPosition);
        vec3 closest = ray * dot(vCenter, ray) - vCenter;
        float altitude = length(closest) / planetRadius - 1.0;
        float density = exp(-max(altitude, 0.0) / 0.028) * (1.0 - smoothstep(0.12, 0.2, altitude));
        float sun = dot(normalize(closest), sunDirectionView);
        float lit = smoothstep(-0.45, 0.65, sun);
        vec3 color = mix(vec3(0.75, 0.36, 0.16), vec3(0.24, 0.52, 1.0), smoothstep(-0.25, 0.3, sun));
        gl_FragColor = vec4(color * density * lit * 0.85, 1.0);
      }
    `,
    transparent: true,
    depthWrite: false,
    side: THREE.BackSide,
    blending: THREE.AdditiveBlending,
  })
  return new THREE.Mesh(new THREE.SphereGeometry(radius * 1.2, 64, 48), material)
}

// The selected asteroid's orbit, brightest at the asteroid and fading out
// behind it. Built with the asteroid at angle 0; the scene turns it to follow.
export function buildOrbitTrail(radius, color) {
  const segments = 256
  const positions = new Float32Array((segments + 1) * 3)
  const colors = new Float32Array((segments + 1) * 3)
  const base = new THREE.Color(color)
  for (let i = 0; i <= segments; i++) {
    const t = i / segments
    const angle = -t * Math.PI * 2
    positions[i * 3] = Math.cos(angle) * radius
    positions[i * 3 + 2] = Math.sin(angle) * radius
    base
      .clone()
      .multiplyScalar(0.05 + 0.5 * Math.pow(1 - t, 3))
      .toArray(colors, i * 3)
  }
  const geometry = new THREE.BufferGeometry()
  geometry.setAttribute('position', new THREE.BufferAttribute(positions, 3))
  geometry.setAttribute('color', new THREE.BufferAttribute(colors, 3))
  return new THREE.Line(
    geometry,
    new THREE.LineBasicMaterial({
      vertexColors: true,
      transparent: true,
      depthWrite: false,
      blending: THREE.AdditiveBlending,
    }),
  )
}

export function clamp(value, min, max) {
  return Math.min(max, Math.max(min, value))
}

// Linearly maps `value` from [inMin, inMax] into [outMin, outMax], clamped —
// used to turn raw API fields (miss distance, relative velocity) into scene
// scale (orbit radius, angular speed) without any one outlier asteroid
// blowing up the whole layout.
export function mapRange(value, inMin, inMax, outMin, outMax) {
  if (!Number.isFinite(value)) return outMin
  const t = clamp((value - inMin) / (inMax - inMin || 1), 0, 1)
  return outMin + t * (outMax - outMin)
}
