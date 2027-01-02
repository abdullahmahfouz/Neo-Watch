import { useEffect, useRef } from 'react'
import * as THREE from 'three'
import { OrbitControls } from 'three/examples/jsm/controls/OrbitControls.js'
import { EffectComposer } from 'three/examples/jsm/postprocessing/EffectComposer.js'
import { RenderPass } from 'three/examples/jsm/postprocessing/RenderPass.js'
import { UnrealBloomPass } from 'three/examples/jsm/postprocessing/UnrealBloomPass.js'
import { OutputPass } from 'three/examples/jsm/postprocessing/OutputPass.js'
import {
  buildAsteroidGeometry,
  buildAtmosphere,
  buildGalaxyBackdrop,
  buildGlowHalo,
  buildLabelSprite,
  buildOrbitTrail,
  buildRingSprite,
  buildRockMaterial,
  buildStars,
  clamp,
  hashSeed,
  mapRange,
  mulberry32,
  sizeLabel,
} from './sceneObjects'
import { formatAsteroidName, kmToLunarDistance, kmhToKmS } from '../lib/format'

const HAZARD_COLOR = '#e8a33d'
const ROCK_COLOR = '#8d8881' // neutral grey; amber is reserved for hazard markers
const SUN_COLOR = '#fff3e0'
const CLICK_DRAG_THRESHOLD = 6 // px — pointerdown/up further apart than this counts as a drag, not a click

const EARTH_ROTATION_SPEED = (2 * Math.PI) / 150 // ~2.5 min per revolution
const CLOUD_ROTATION_SPEED = EARTH_ROTATION_SPEED * 1.12
const HAZARD_PULSE_HZ = (2 * Math.PI) / 3 // 3s breathing period
const ROCK_DETAIL = 14
const SELECTED_ROCK_DETAIL = 44
// Orbits slow right down while an asteroid is selected, so the close-up holds
// its composition instead of racing around the planet.
const SELECTED_TIME_SCALE = 0.05
const ORBIT_RADIUS_MIN = 2.4
const ORBIT_RADIUS_MAX = 6.4
const ANGULAR_SPEED_MIN = 0.05
const ANGULAR_SPEED_MAX = 0.42
const CAMERA_TWEEN_MS = 2000
const DEFAULT_CAMERA_POS = new THREE.Vector3(5, 3.2, 7)
const DEFAULT_TARGET = new THREE.Vector3(0, 0, 0)
const WORLD_UP = new THREE.Vector3(0, 1, 0)

function easeInOutCubic(t) {
  return t < 0.5 ? 4 * t * t * t : 1 - Math.pow(-2 * t + 2, 3) / 2
}

// Moves between two points by swinging around the origin rather than cutting
// straight across, so a camera move never flies through Earth.
function arcLerp(out, from, to, t) {
  const fromLength = from.length()
  const toLength = to.length()
  if (fromLength < 1e-4 || toLength < 1e-4) return out.lerpVectors(from, to, t)
  const swing = new THREE.Quaternion().setFromUnitVectors(
    from.clone().divideScalar(fromLength),
    to.clone().divideScalar(toLength),
  )
  return out
    .copy(from)
    .divideScalar(fromLength)
    .applyQuaternion(new THREE.Quaternion().slerp(swing, t))
    .multiplyScalar(THREE.MathUtils.lerp(fromLength, toLength, t))
}

// The main Orbit view's 3D scene: Earth with a day/night terminator and a thin
// atmosphere, a Milky Way backdrop, and every tracked asteroid as a cratered
// rock orbiting at a radius/speed derived from its actual miss distance and
// relative velocity. Hovering enlarges and labels a rock; clicking flies the
// camera to a close-up with Earth behind it; clicking empty space (or
// `onSelect(null)`) flies back out. `focusAreaRef` points at the part of the
// page no panel covers, and the view is centred there. Mounts once and updates
// in place as `rows`/`selectedId` change, reading them via refs so it never
// needs to tear down and rebuild the whole scene.
export function SystemScene({ rows, selectedId, onSelect, onUnavailable, focusAreaRef }) {
  const containerRef = useRef(null)
  const rowsRef = useRef(rows)
  const selectedIdRef = useRef(selectedId)
  const onSelectRef = useRef(onSelect)
  const onUnavailableRef = useRef(onUnavailable)

  useEffect(() => {
    rowsRef.current = rows
  }, [rows])
  useEffect(() => {
    selectedIdRef.current = selectedId
  }, [selectedId])
  useEffect(() => {
    onSelectRef.current = onSelect
  }, [onSelect])
  useEffect(() => {
    onUnavailableRef.current = onUnavailable
  }, [onUnavailable])

  useEffect(() => {
    const container = containerRef.current
    if (!container) return

    const scene = new THREE.Scene()
    const camera = new THREE.PerspectiveCamera(
      50,
      container.clientWidth / Math.max(container.clientHeight, 1),
      0.02,
      600,
    )
    camera.position.copy(DEFAULT_CAMERA_POS)
    camera.lookAt(DEFAULT_TARGET)

    let renderer
    try {
      renderer = new THREE.WebGLRenderer({ antialias: true, alpha: true })
    } catch {
      onUnavailableRef.current?.()
      return
    }
    renderer.setPixelRatio(Math.min(window.devicePixelRatio, 2))
    renderer.setSize(container.clientWidth, container.clientHeight)
    renderer.toneMapping = THREE.ACESFilmicToneMapping
    renderer.toneMappingExposure = 1.15
    container.appendChild(renderer.domElement)

    const reducedMotion = window.matchMedia('(prefers-reduced-motion: reduce)').matches

    // --- postprocessing: a restrained bloom for the sun, city lights and the
    // ocean glint. The composer draws off-screen, where the renderer's own
    // `antialias` has no effect, so its target needs samples of its own ---
    const drawSize = renderer.getDrawingBufferSize(new THREE.Vector2())
    const composer = new EffectComposer(
      renderer,
      new THREE.WebGLRenderTarget(drawSize.x, drawSize.y, {
        type: THREE.HalfFloatType,
        samples: 4,
      }),
    )
    composer.addPass(new RenderPass(scene, camera))
    const bloomPass = new UnrealBloomPass(
      new THREE.Vector2(container.clientWidth, container.clientHeight),
      0.28,
      0.5,
      1,
    )
    composer.addPass(bloomPass)
    composer.addPass(new OutputPass())

    const controls = new OrbitControls(camera, renderer.domElement)
    // Vertical swipes still scroll the page on phones; sideways ones turn the scene.
    renderer.domElement.style.touchAction = 'pan-y'
    controls.enableDamping = true
    controls.dampingFactor = 0.08
    controls.minDistance = 0.3
    controls.maxDistance = 40
    controls.autoRotate = !reducedMotion
    controls.autoRotateSpeed = 0.25
    controls.target.copy(DEFAULT_TARGET)

    // --- lighting: one strong sun and just enough fill to keep night sides
    // readable. The sun is placed relative to the camera by aimSun() ---
    scene.add(new THREE.AmbientLight('#5b6b88', 0.35))
    const sunDirection = new THREE.Vector3()
    const sunLight = new THREE.DirectionalLight(SUN_COLOR, 3.4)
    scene.add(sunLight)
    const sunRadius = 2.5
    const sunGroup = new THREE.Group()
    sunGroup.add(
      new THREE.Mesh(
        new THREE.SphereGeometry(sunRadius, 32, 32),
        new THREE.MeshBasicMaterial({ color: new THREE.Color(SUN_COLOR).multiplyScalar(4) }),
      ),
    )
    sunGroup.add(buildGlowHalo(sunRadius, SUN_COLOR, 1.6))
    scene.add(sunGroup)

    // Light comes from the upper left of a given viewpoint, so what you are
    // looking at always shows both a lit side and a shadow side.
    function aimSun(cameraPos, targetPos, out) {
      const back = cameraPos.clone().sub(targetPos).normalize()
      const right = new THREE.Vector3().crossVectors(WORLD_UP, back).normalize()
      const up = new THREE.Vector3().crossVectors(back, right)
      return out
        .set(0, 0, 0)
        .addScaledVector(right, -0.78)
        .addScaledVector(up, 0.34)
        .addScaledVector(back, 0.52)
        .normalize()
    }
    aimSun(DEFAULT_CAMERA_POS, DEFAULT_TARGET, sunDirection)

    // --- earth: real NASA day/normal/specular/night-lights/cloud maps, driven
    // by a custom day/night terminator shader (the same technique behind the
    // official three.js Earth example) instead of one flat MeshStandardMaterial
    // pass — that flattened the sphere into a uniformly-lit, muddy-tinted ball
    // with no ocean glint and no night side, which read as "ugly" rather than
    // photoreal ---
    const textureLoader = new THREE.TextureLoader()
    const anisotropy = renderer.capabilities.getMaxAnisotropy()
    const dayMap = textureLoader.load('/textures/earth_atmos_2048.jpg')
    dayMap.colorSpace = THREE.SRGBColorSpace
    const nightMap = textureLoader.load('/textures/earth_lights_2048.png')
    nightMap.colorSpace = THREE.SRGBColorSpace
    const normalMap = textureLoader.load('/textures/earth_normal_2048.jpg')
    const specularMap = textureLoader.load('/textures/earth_specular_2048.jpg')
    const cloudsMap = textureLoader.load('/textures/earth_clouds_1024.png')
    cloudsMap.colorSpace = THREE.SRGBColorSpace
    cloudsMap.wrapS = THREE.RepeatWrapping
    for (const map of [dayMap, nightMap, normalMap, specularMap, cloudsMap]) {
      map.anisotropy = anisotropy
    }

    const earthGroup = new THREE.Group()
    const earthGeometry = new THREE.SphereGeometry(1, 96, 96)
    earthGeometry.computeTangents()
    const sunDirectionView = { value: new THREE.Vector3() }
    const cloudOffset = { value: 0 }
    const earthMaterial = new THREE.ShaderMaterial({
      uniforms: {
        dayMap: { value: dayMap },
        nightMap: { value: nightMap },
        normalMap: { value: normalMap },
        specularMap: { value: specularMap },
        cloudsMap: { value: cloudsMap },
        sunDirectionView,
        cloudOffset,
        normalScale: { value: 0.6 },
      },
      vertexShader: `
        attribute vec4 tangent;
        varying vec2 vUv;
        varying vec3 vNormal;
        varying vec3 vTangent;
        varying vec3 vBitangent;
        varying vec3 vViewPosition;
        void main() {
          vUv = uv;
          vNormal = normalize(normalMatrix * normal);
          vTangent = normalize(normalMatrix * tangent.xyz);
          vBitangent = normalize(cross(vNormal, vTangent) * tangent.w);
          vec4 mvPosition = modelViewMatrix * vec4(position, 1.0);
          vViewPosition = -mvPosition.xyz;
          gl_Position = projectionMatrix * mvPosition;
        }
      `,
      fragmentShader: `
        uniform sampler2D dayMap;
        uniform sampler2D nightMap;
        uniform sampler2D normalMap;
        uniform sampler2D specularMap;
        uniform vec3 sunDirectionView;
        uniform sampler2D cloudsMap;
        uniform float cloudOffset;
        uniform float normalScale;
        varying vec2 vUv;
        varying vec3 vNormal;
        varying vec3 vTangent;
        varying vec3 vBitangent;
        varying vec3 vViewPosition;

        void main() {
          vec3 dayColor = texture2D(dayMap, vUv).rgb;
          vec3 nightColor = texture2D(nightMap, vUv).rgb;
          // Source mask is bright on ocean / dark on land — used directly as
          // a specular gate rather than fed into a roughness slot, which
          // expects the opposite convention.
          float oceanMask = texture2D(specularMap, vUv).r;

          vec3 mapN = texture2D(normalMap, vUv).xyz * 2.0 - 1.0;
          mapN.xy *= normalScale;
          mat3 TBN = mat3(normalize(vTangent), normalize(vBitangent), normalize(vNormal));
          vec3 N = normalize(TBN * mapN);

          vec3 L = normalize(sunDirectionView);
          float NdotL = dot(N, L);
          float facing = dot(normalize(vNormal), L);
          float day = smoothstep(-0.12, 0.25, facing);

          vec3 V = normalize(vViewPosition);
          vec3 H = normalize(L + V);
          // A broad, soft sheen on water; capped low so it never burns out.
          float glint = pow(max(dot(N, H), 0.0), 90.0) * oceanMask * day * 0.16;

          float cloudShadow = 1.0 - texture2D(cloudsMap, vec2(vUv.x + cloudOffset, vUv.y)).r * 0.35;
          vec3 color = dayColor * max(NdotL, 0.0) * 2.1 * day * cloudShadow;
          color += vec3(1.0, 0.9, 0.74) * glint;
          // City lights fade in only once the ground is properly dark.
          float night = 1.0 - smoothstep(-0.22, 0.05, facing);
          color += nightColor * nightColor * vec3(1.0, 0.78, 0.5) * 7.0 * night;
          color += dayColor * vec3(0.3, 0.45, 0.8) * 0.045;

          // Haze thickens toward the limb, and turns warm along the terminator.
          float rim = pow(1.0 - max(dot(normalize(vNormal), V), 0.0), 3.2);
          float dusk = exp(-pow(facing / 0.14, 2.0));
          vec3 haze = mix(vec3(0.26, 0.52, 1.0), vec3(1.0, 0.45, 0.2), dusk * 0.6);
          color += haze * (rim * 0.75 + 0.025) * smoothstep(-0.2, 0.35, facing);

          gl_FragColor = vec4(color, 1.0);
        }
      `,
    })
    const earthMesh = new THREE.Mesh(earthGeometry, earthMaterial)
    earthGroup.add(earthMesh)

    const cloudMesh = new THREE.Mesh(
      new THREE.SphereGeometry(1.012, 64, 64),
      new THREE.MeshLambertMaterial({
        map: cloudsMap,
        alphaMap: cloudsMap,
        transparent: true,
        opacity: 0.85,
        depthWrite: false,
      }),
    )
    earthGroup.add(cloudMesh)

    earthGroup.add(buildAtmosphere(1, sunDirectionView))

    const earthLabel = buildLabelSprite('EARTH', { color: '#8a8d93', pixelSize: 11 })
    earthLabel.position.set(0, -1.2, 0)
    earthGroup.add(earthLabel)
    scene.add(earthGroup)

    // --- sky ---
    const sky = new THREE.Group()
    sky.add(buildGalaxyBackdrop(300, 11))
    sky.add(buildStars(5200, 280, 7, renderer.getPixelRatio()))
    scene.add(sky)

    // --- asteroid markers: every one a real irregular rock, orbiting Earth at
    // a radius/speed derived from its actual miss distance / relative velocity ---
    const markerGroup = new THREE.Group()
    scene.add(markerGroup)
    const trajectoryGroup = new THREE.Group()
    scene.add(trajectoryGroup)
    const hoverGroup = new THREE.Group()
    scene.add(hoverGroup)
    const markersById = new Map()
    let hoveredId = null
    let detailedMarker = null

    function clearGroup(group) {
      for (const obj of [...group.children]) {
        group.remove(obj)
        // Recursive: marker meshes now carry an invisible hit-sphere child
        // (see rebuildMarkers), so a shallow dispose would leak its geometry.
        obj.traverse((child) => {
          child.geometry?.dispose()
          // Material.dispose() doesn't cascade to the textures it references —
          // buildLabelSprite() allocates a fresh CanvasTexture per call, and this
          // group gets rebuilt on nearly every hover/selection change, so skipping
          // this leaks a GPU texture each time.
          child.material?.map?.dispose()
          child.material?.dispose()
        })
      }
    }

    function rebuildMarkers() {
      clearGroup(markerGroup)
      markersById.clear()
      detailedMarker = null
      // A row-set change (e.g. a re-ingest) can drop the marker currently
      // hovered out from under the pointer — without this the hover label
      // stays frozen pointing at a mesh that no longer exists.
      if (hoveredId != null) {
        hoveredId = null
        clearGroup(hoverGroup)
      }
      // Every tracked row gets a marker — dropping the tail past some cap
      // would silently make "most hazardous / highest-energy" asteroids the
      // only ones a user could ever see or select in the 3D view.
      for (const row of rowsRef.current) {
        const seed = hashSeed(row.asteroid.id)
        const rand = mulberry32(seed)
        const approach = row.approach
        const lunarDistance = kmToLunarDistance(approach?.missDistanceKm) ?? 20
        const relativeKms = kmhToKmS(approach?.relativeVelocityKmh) ?? 15

        const orbitRadius = mapRange(
          Math.log10(1 + Math.max(lunarDistance, 0)),
          0,
          2.6,
          ORBIT_RADIUS_MIN,
          ORBIT_RADIUS_MAX,
        )
        const angularSpeed = mapRange(relativeKms, 3, 40, ANGULAR_SPEED_MIN, ANGULAR_SPEED_MAX)
        const phase = rand() * Math.PI * 2
        // Random orbital-plane tilt so orbits scatter in 3D rather than stacking coplanar.
        const orbitQuat = new THREE.Quaternion().setFromEuler(
          new THREE.Euler((rand() - 0.5) * Math.PI * 0.7, 0, (rand() - 0.5) * Math.PI * 0.7),
        )

        const avgDiameterKm =
          ((row.asteroid.estimatedDiameterMinKm ?? 0.05) +
            (row.asteroid.estimatedDiameterMaxKm ?? 0.15)) /
          2
        const rockRadius = clamp(0.1 + avgDiameterKm * 0.018, 0.08, 0.34)
        const hazardous = row.asteroid.isPotentiallyHazardous

        // Seeded per-rock jitter so the field reads as distinct bodies.
        const rockColor = new THREE.Color(ROCK_COLOR).offsetHSL(
          (rand() - 0.5) * 0.04,
          (rand() - 0.5) * 0.06,
          (rand() - 0.5) * 0.14,
        )
        // Rocks are built at unit size and scaled, so one shader suits them all.
        const mesh = new THREE.Mesh(
          buildAsteroidGeometry(seed, ROCK_DETAIL),
          buildRockMaterial(rockColor),
        )
        mesh.scale.setScalar(rockRadius)
        mesh.quaternion.setFromEuler(new THREE.Euler(rand() * 6.3, rand() * 6.3, rand() * 6.3))
        mesh.userData = {
          id: row.asteroid.id,
          seed,
          orbitRadius,
          angularSpeed,
          phase,
          orbitQuat,
          rockRadius,
          spinAxis: new THREE.Vector3(rand() - 0.5, rand() + 0.2, rand() - 0.5).normalize(),
          spinSpeed: 0.08 + rand() * 0.14,
        }
        // Small rocks are only a few pixels wide, so an invisible, larger
        // sphere gives every marker a forgiving click target.
        const hitMesh = new THREE.Mesh(
          new THREE.SphereGeometry(Math.max(1.8, 0.16 / rockRadius), 12, 12),
          new THREE.MeshBasicMaterial({ visible: false }),
        )
        hitMesh.userData = mesh.userData
        mesh.add(hitMesh)
        if (hazardous) {
          const ring = buildRingSprite(HAZARD_COLOR)
          ring.scale.setScalar(3.6)
          mesh.userData.ring = ring
          mesh.add(ring)
        }
        markerGroup.add(mesh)
        markersById.set(row.asteroid.id, mesh)
      }
    }
    rebuildMarkers()

    // Only the selected rock fills enough of the screen to need a dense mesh.
    function setDetailedMarker(marker) {
      if (detailedMarker === marker) return
      for (const [target, detail] of [
        [detailedMarker, ROCK_DETAIL],
        [marker, SELECTED_ROCK_DETAIL],
      ]) {
        if (!target) continue
        target.geometry.dispose()
        target.geometry = buildAsteroidGeometry(target.userData.seed, detail)
      }
      detailedMarker = marker
    }

    function rebuildSelectionVisual(id) {
      clearGroup(trajectoryGroup)
      const marker = id == null ? null : (markersById.get(id) ?? null)
      setDetailedMarker(marker)
      const row = marker && rowsRef.current.find((r) => r.asteroid.id === id)
      if (!row) return

      trajectoryGroup.add(buildOrbitTrail(marker.userData.orbitRadius, HAZARD_COLOR))
      const label = buildLabelSprite(formatAsteroidName(row.asteroid.name).toUpperCase(), {
        color: HAZARD_COLOR,
      })
      label.center.set(0.5, -0.4)
      trajectoryGroup.add(label)
    }

    function updateHoverLabel(id) {
      clearGroup(hoverGroup)
      if (id == null || id === selectedIdRef.current) return
      const row = rowsRef.current.find((r) => r.asteroid.id === id)
      if (!row) return
      const label = buildLabelSprite(formatAsteroidName(row.asteroid.name).toUpperCase(), {
        color: '#ededec',
      })
      label.center.set(0.5, -0.4)
      hoverGroup.add(label)
    }

    // --- framing: keep the subject centred in the part of the page that no
    // panel covers. `fit` pulls the camera back when that area is short ---
    const view = { x: 0, y: 0, goalX: 0, goalY: 0, fit: 1 }
    function measureFocusArea() {
      const width = container.clientWidth
      const height = container.clientHeight
      const area = focusAreaRef?.current?.getBoundingClientRect()
      if (area && area.width > 0 && area.height > 120) {
        const bounds = container.getBoundingClientRect()
        view.goalX = width / 2 - (area.left - bounds.left + area.width / 2)
        view.goalY = height / 2 - (area.top - bounds.top + area.height / 2)
        view.fit = clamp(height / (area.height * 1.25), 1, 1.9)
      } else {
        // Small screens: the asteroid chip sits above the globe.
        view.goalX = 0
        view.goalY = -height * (selectedIdRef.current == null ? 0.03 : 0.09)
        view.fit = 1
      }
    }

    // Where the camera goes for a selection: just beyond the asteroid, looking
    // back so Earth sits behind it — beside it on wide screens, above on tall.
    function selectionPose(marker, outPos, outTarget) {
      const rock = marker.position
      const outward = rock.clone().normalize()
      const side = new THREE.Vector3().crossVectors(WORLD_UP, outward).normalize()
      const up = new THREE.Vector3().crossVectors(outward, side)
      const portrait = container.clientWidth < container.clientHeight * 0.9
      const distance = marker.userData.rockRadius * (portrait ? 15 : 9.5) * view.fit
      const swing = THREE.MathUtils.degToRad(portrait ? 24 : 27)
      const offset = outward
        .clone()
        .multiplyScalar(Math.cos(swing))
        .addScaledVector(portrait ? up : side, Math.sin(swing))
        .addScaledVector(up, portrait ? 0 : 0.12)
        .multiplyScalar(distance)
      outPos.copy(rock).add(offset)
      const toRock = rock.clone().sub(outPos).normalize()
      const toEarth = outPos.clone().negate().normalize()
      outTarget
        .copy(toRock.lerp(toEarth, 0.45).normalize())
        .multiplyScalar(distance)
        .add(outPos)
    }

    let cameraTween = null
    function startCameraTween(id) {
      measureFocusArea()
      const marker = id == null ? null : markersById.get(id)
      if (id != null && !marker) return
      cameraTween = {
        marker,
        fromPos: camera.position.clone(),
        fromTarget: controls.target.clone(),
        toPos: DEFAULT_CAMERA_POS.clone(),
        toTarget: DEFAULT_TARGET.clone(),
        fromSun: sunDirection.clone(),
        startMs: performance.now(),
        durationMs: reducedMotion ? 1 : CAMERA_TWEEN_MS,
      }
    }
    // Grabbing the scene hands the camera to the user straight away.
    function cancelCameraTween() {
      cameraTween = null
    }
    controls.addEventListener('start', cancelCameraTween)

    // --- hover + click-to-select / click-empty-to-deselect ---
    const raycaster = new THREE.Raycaster()
    let downPos = null

    function raycastMarkers(e) {
      const rect = renderer.domElement.getBoundingClientRect()
      const ndc = new THREE.Vector2(
        ((e.clientX - rect.left) / rect.width) * 2 - 1,
        -((e.clientY - rect.top) / rect.height) * 2 + 1,
      )
      raycaster.setFromCamera(ndc, camera)
      // Recursive: each marker's invisible hit-sphere is a child, not a
      // sibling, of the visible rock mesh.
      return raycaster.intersectObjects(markerGroup.children, true)
    }

    function setHovered(id) {
      if (id === hoveredId) return
      hoveredId = id
      renderer.domElement.style.cursor = id != null ? 'pointer' : ''
      updateHoverLabel(id)
    }
    function onPointerMove(e) {
      // Touch has no hover; a tap would otherwise leave a rock stuck in it.
      if (e.pointerType === 'touch') return
      const hits = raycastMarkers(e)
      setHovered(hits.length > 0 ? hits[0].object.userData.id : null)
    }
    function onPointerLeave() {
      setHovered(null)
    }
    function onPointerDown(e) {
      downPos = { x: e.clientX, y: e.clientY }
    }
    function onPointerUp(e) {
      if (!downPos) return
      const dx = e.clientX - downPos.x
      const dy = e.clientY - downPos.y
      downPos = null
      if (Math.hypot(dx, dy) > CLICK_DRAG_THRESHOLD) return

      const hits = raycastMarkers(e)
      onSelectRef.current?.(hits.length > 0 ? hits[0].object.userData.id : null)
    }
    renderer.domElement.addEventListener('pointermove', onPointerMove)
    renderer.domElement.addEventListener('pointerleave', onPointerLeave)
    renderer.domElement.addEventListener('pointerdown', onPointerDown)
    renderer.domElement.addEventListener('pointerup', onPointerUp)

    // --- animation loop ---
    let frameId
    let lastRows = rowsRef.current
    let lastSelected
    let lastMs = performance.now()
    let elapsed = 0 // real seconds, for Earth's spin and the hazard pulse
    let orbitTime = 0 // slows down while an asteroid is selected
    let timeScale = 1
    const followQuat = new THREE.Quaternion()
    const lastFollowPos = new THREE.Vector3()
    const sunGoal = new THREE.Vector3()
    measureFocusArea()
    function animate() {
      const now = performance.now()
      // Capped so returning to a background tab doesn't jump the scene ahead.
      const delta = Math.min((now - lastMs) / 1000, 0.1)
      lastMs = now
      elapsed += delta
      const ease = 1 - Math.exp(-delta * 4)
      earthMesh.rotation.y = elapsed * EARTH_ROTATION_SPEED
      cloudMesh.rotation.y = elapsed * CLOUD_ROTATION_SPEED
      cloudOffset.value = (earthMesh.rotation.y - cloudMesh.rotation.y) / (2 * Math.PI)

      if (rowsRef.current !== lastRows) {
        lastRows = rowsRef.current
        rebuildMarkers()
        rebuildSelectionVisual(selectedIdRef.current)
        lastSelected = selectedIdRef.current
      }
      if (selectedIdRef.current !== lastSelected) {
        lastSelected = selectedIdRef.current
        rebuildSelectionVisual(selectedIdRef.current)
        startCameraTween(selectedIdRef.current)
      }
      controls.autoRotate =
        !reducedMotion && selectedIdRef.current == null && hoveredId == null

      const selectedMarker = markersById.get(selectedIdRef.current) ?? null
      // Pointing at a rock holds it still enough to click.
      if (hoveredId != null) timeScale = Math.min(timeScale, SELECTED_TIME_SCALE)
      else timeScale += ((selectedMarker ? SELECTED_TIME_SCALE : 1) - timeScale) * ease
      orbitTime += delta * timeScale
      if (selectedMarker) lastFollowPos.copy(selectedMarker.position)

      for (const marker of markerGroup.children) {
        const { orbitRadius, angularSpeed, phase, orbitQuat, id, rockRadius, ring } = marker.userData
        const angle = phase + orbitTime * angularSpeed
        marker.position
          .set(Math.cos(angle) * orbitRadius, 0, Math.sin(angle) * orbitRadius)
          .applyQuaternion(orbitQuat)
        marker.rotateOnAxis(marker.userData.spinAxis, marker.userData.spinSpeed * delta)

        if (ring) {
          const pulse = 0.5 + 0.5 * Math.sin(elapsed * HAZARD_PULSE_HZ)
          // The close-up already says "hazardous" on its card.
          const goal = marker === selectedMarker ? 0 : 0.35 + 0.4 * pulse
          ring.material.opacity += (goal - ring.material.opacity) * ease
        }

        const targetScale = rockRadius * (id === hoveredId && marker !== selectedMarker ? 1.35 : 1)
        marker.scale.setScalar(THREE.MathUtils.lerp(marker.scale.x, targetScale, ease * 2))
      }

      if (hoveredId != null && hoverGroup.children.length > 0) {
        const marker = markersById.get(hoveredId)
        if (marker) {
          sizeLabel(hoverGroup.children[0], camera, container.clientHeight)
          hoverGroup.children[0].position
            .copy(marker.position)
            .add(new THREE.Vector3(0, marker.userData.rockRadius * 1.5, 0))
        }
      }

      if (selectedMarker && trajectoryGroup.children.length >= 2) {
        const [trail, label] = trajectoryGroup.children
        const { orbitQuat, phase, angularSpeed, rockRadius } = selectedMarker.userData
        trail.quaternion
          .setFromAxisAngle(WORLD_UP, -(phase + orbitTime * angularSpeed))
          .premultiply(orbitQuat)
        sizeLabel(label, camera, container.clientHeight)
        label.position.copy(selectedMarker.position).addScaledVector(WORLD_UP, rockRadius * 1.25)
      }
      sizeLabel(earthLabel, camera, container.clientHeight)
      // In a close-up the two labels can land on top of each other.
      earthLabel.visible = !selectedMarker

      if (cameraTween) {
        const t = clamp((now - cameraTween.startMs) / cameraTween.durationMs, 0, 1)
        const eased = easeInOutCubic(t)
        const { marker, toPos, toTarget, fromPos, fromTarget, fromSun } = cameraTween
        // The asteroid is still moving, so aim at where it is now.
        if (marker) selectionPose(marker, toPos, toTarget)
        arcLerp(camera.position, fromPos, toPos, eased)
        controls.target.lerpVectors(fromTarget, toTarget, eased)
        aimSun(toPos, toTarget, sunGoal)
        sunDirection.lerpVectors(fromSun, sunGoal, eased).normalize()
        if (t >= 1) cameraTween = null
      } else if (selectedMarker) {
        // Travel with the asteroid, turning about Earth so both stay framed.
        followQuat.setFromUnitVectors(
          lastFollowPos.normalize(),
          selectedMarker.position.clone().normalize(),
        )
        camera.position.applyQuaternion(followQuat)
        controls.target.applyQuaternion(followQuat)
      }

      view.x += (view.goalX - view.x) * ease
      view.y += (view.goalY - view.y) * ease
      camera.setViewOffset(
        container.clientWidth,
        container.clientHeight,
        view.x,
        view.y,
        container.clientWidth,
        container.clientHeight,
      )

      sunLight.position.copy(sunDirection).multiplyScalar(20)
      sunGroup.position.copy(sunDirection).multiplyScalar(90)
      sky.position.copy(camera.position)
      controls.update()
      // camera.matrixWorldInverse is only refreshed by updateMatrixWorld(),
      // which the renderer normally calls internally during render() — too
      // late to read here. Calling it explicitly makes matrixWorldInverse
      // reflect this frame's camera (post autoRotate / selection tween)
      // instead of the previous frame's, before the Earth shader reads it.
      camera.updateMatrixWorld()
      sunDirectionView.value.copy(sunDirection).transformDirection(camera.matrixWorldInverse)
      composer.render()
      frameId = requestAnimationFrame(animate)
    }
    animate()

    function handleResize() {
      const { clientWidth, clientHeight } = container
      if (clientWidth === 0 || clientHeight === 0) return
      camera.aspect = clientWidth / clientHeight
      camera.updateProjectionMatrix()
      renderer.setSize(clientWidth, clientHeight)
      // composer.setSize() already forwards pixel-ratio-scaled dimensions to
      // every pass, bloomPass included — a separate bloomPass.setSize() call
      // here would pass unscaled CSS pixels and undo that scaling on HiDPI.
      composer.setSize(clientWidth, clientHeight)
      measureFocusArea()
    }
    const resizeObserver = new ResizeObserver(handleResize)
    resizeObserver.observe(container)
    const focusObserver = new ResizeObserver(measureFocusArea)
    if (focusAreaRef?.current) focusObserver.observe(focusAreaRef.current)

    return () => {
      cancelAnimationFrame(frameId)
      resizeObserver.disconnect()
      focusObserver.disconnect()
      renderer.domElement.removeEventListener('pointermove', onPointerMove)
      renderer.domElement.removeEventListener('pointerleave', onPointerLeave)
      renderer.domElement.removeEventListener('pointerdown', onPointerDown)
      renderer.domElement.removeEventListener('pointerup', onPointerUp)
      controls.removeEventListener('start', cancelCameraTween)
      controls.dispose()
      // EffectComposer.dispose() only frees its own two internal render
      // targets and copy pass — it doesn't cascade to the passes it holds,
      // so bloomPass's ~11 render targets and 3 shader materials need
      // disposing explicitly or every unmount leaks a full set of them.
      bloomPass.dispose()
      composer.dispose()
      renderer.dispose()
      container.removeChild(renderer.domElement)
      dayMap.dispose()
      nightMap.dispose()
      normalMap.dispose()
      specularMap.dispose()
      scene.traverse((obj) => {
        if (obj.geometry) obj.geometry.dispose()
        if (obj.material) {
          const materials = Array.isArray(obj.material) ? obj.material : [obj.material]
          for (const m of materials) {
            for (const slot of ['map', 'normalMap', 'roughnessMap', 'alphaMap']) {
              m[slot]?.dispose()
            }
            m.dispose()
          }
        }
      })
    }
    // Mount-once by design — props are read via refs above so this never
    // needs to re-run (see the component doc comment).
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [])

  return <div ref={containerRef} className="absolute inset-0" />
}
