// Adapted from minecraft-builder-skill scripts/run-build.mjs (Apache-2.0).
import * as lodestone from "@mattzh72/lodestone";
const {BlockState,NbtByte,NbtCompound,NbtDouble,NbtFloat,NbtInt,NbtList,NbtLong,NbtShort,NbtString,Structure}=lodestone;
function tuple(value, label) {
  if (!Array.isArray(value) || value.length !== 3) {
    throw new Error(`${label} must be a three-number array`)
  }
  const out = value.map(Number)
  if (!out.every(Number.isFinite)) {
    throw new Error(`${label} must contain finite numbers`)
  }
  return out.map(Math.trunc)
}

function normalizeSize(size) {
  const out = tuple(size, 'size')
  if (!out.every(value => value > 0)) {
    throw new Error('size values must be positive')
  }
  return out
}

function normalizeBlock(block, properties) {
  if (block instanceof BlockState) {
    return { name: block.getName().toString(), properties: normalizeProperties(properties ?? block.getProperties(), 'properties') }
  }
  if (typeof block === 'string') {
    const state = BlockState.parse(block)
    return {
      name: state.getName().toString(),
      properties: normalizeProperties(properties ?? state.getProperties(), 'properties'),
    }
  }
  if (block && typeof block === 'object') {
    const name = block.name ?? block.id
    if (!name) throw new Error('block object requires name or id')
    return { name: String(name), properties: normalizeProperties(properties ?? block.properties, 'properties') }
  }
  throw new Error('block must be a block id string, state string, BlockState, or block object')
}

function normalizeProperties(properties, label) {
  if (properties === undefined) return undefined
  if (!properties || typeof properties !== 'object' || Array.isArray(properties)) {
    throw new Error(`${label} must be an object with string values`)
  }
  const normalized = {}
  for (const [key, value] of Object.entries(properties)) {
    if (typeof value !== 'string') {
      throw new Error(`${label}.${key} must be a string`)
    }
    normalized[key] = value
  }
  return normalized
}

function assertInside(structure, pos) {
  if (!structure.isInside(pos)) {
    const size = structure.getSize()
    throw new Error(`Position [${pos.join(', ')}] is outside structure size [${size.join(', ')}]`)
  }
}

function setBlock(structure, posInput, block, properties, nbt) {
  const pos = tuple(posInput, 'pos')
  assertInside(structure, pos)
  const normalized = normalizeBlock(block, properties)
  structure.addBlock(pos, normalized.name, normalized.properties, nbt)
  return structure
}

function forBox(fromInput, toInput, fn) {
  const from = tuple(fromInput, 'from')
  const to = tuple(toInput, 'to')
  const min = from.map((value, index) => Math.min(value, to[index]))
  const max = from.map((value, index) => Math.max(value, to[index]))
  for (let x = min[0]; x <= max[0]; x += 1) {
    for (let y = min[1]; y <= max[1]; y += 1) {
      for (let z = min[2]; z <= max[2]; z += 1) {
        fn([x, y, z], min, max)
      }
    }
  }
}

function fill(structure, from, to, block, properties, nbt) {
  forBox(from, to, pos => setBlock(structure, pos, block, properties, nbt))
  return structure
}

function hollowBox(structure, from, to, block, properties, nbt) {
  forBox(from, to, (pos, min, max) => {
    const isSurface = pos.some((value, index) => value === min[index] || value === max[index])
    if (isSurface) setBlock(structure, pos, block, properties, nbt)
  })
  return structure
}

function line(structure, fromInput, toInput, block, properties, nbt) {
  const from = tuple(fromInput, 'from')
  const to = tuple(toInput, 'to')
  const steps = Math.max(...from.map((value, index) => Math.abs(to[index] - value)))
  if (steps === 0) return setBlock(structure, from, block, properties, nbt)
  const seen = new Set()
  for (let step = 0; step <= steps; step += 1) {
    const t = step / steps
    const pos = from.map((value, index) => Math.round(value + (to[index] - value) * t))
    const key = pos.join(',')
    if (!seen.has(key)) {
      seen.add(key)
      setBlock(structure, pos, block, properties, nbt)
    }
  }
  return structure
}

function sphere(structure, centerInput, radiusInput, block, options = {}) {
  const center = tuple(centerInput, 'center')
  const radius = Number(radiusInput)
  if (!Number.isFinite(radius) || radius <= 0) throw new Error('radius must be positive')
  const filled = options.filled ?? true
  const radiusSq = radius * radius
  const innerRadiusSq = Math.max(0, radius - 1) * Math.max(0, radius - 1)
  const ceil = Math.ceil(radius)
  for (let x = center[0] - ceil; x <= center[0] + ceil; x += 1) {
    for (let y = center[1] - ceil; y <= center[1] + ceil; y += 1) {
      for (let z = center[2] - ceil; z <= center[2] + ceil; z += 1) {
        const distanceSq = (x - center[0]) ** 2 + (y - center[1]) ** 2 + (z - center[2]) ** 2
        if (distanceSq <= radiusSq && (filled || distanceSq >= innerRadiusSq)) {
          setBlock(structure, [x, y, z], block, options.properties, options.nbt)
        }
      }
    }
  }
  return structure
}

function cylinder(structure, centerInput, radiusInput, yRangeInput, block, options = {}) {
  const center = tuple(centerInput, 'center')
  const yRange = Array.isArray(yRangeInput) ? yRangeInput.map(Number) : [center[1], Number(yRangeInput)]
  if (yRange.length !== 2 || !yRange.every(Number.isFinite)) throw new Error('yRange must be [minY, maxY]')
  const radius = Number(radiusInput)
  if (!Number.isFinite(radius) || radius <= 0) throw new Error('radius must be positive')
  const filled = options.filled ?? true
  const radiusSq = radius * radius
  const innerRadiusSq = Math.max(0, radius - 1) * Math.max(0, radius - 1)
  const ceil = Math.ceil(radius)
  const minY = Math.trunc(Math.min(...yRange))
  const maxY = Math.trunc(Math.max(...yRange))
  for (let x = center[0] - ceil; x <= center[0] + ceil; x += 1) {
    for (let z = center[2] - ceil; z <= center[2] + ceil; z += 1) {
      const distanceSq = (x - center[0]) ** 2 + (z - center[2]) ** 2
      if (distanceSq <= radiusSq && (filled || distanceSq >= innerRadiusSq)) {
        for (let y = minY; y <= maxY; y += 1) {
          setBlock(structure, [x, y, z], block, options.properties, options.nbt)
        }
      }
    }
  }
  return structure
}

function toNbtTag(value) {
  if (value && typeof value.getId === 'function') return value
  if (typeof value === 'string') return new NbtString(value)
  if (typeof value === 'boolean') return new NbtByte(value ? 1 : 0)
  if (typeof value === 'number') return Number.isInteger(value) ? new NbtInt(value) : new NbtDouble(value)
  if (Array.isArray(value)) return new NbtList(value.map(toNbtTag))
  if (value && typeof value === 'object') return createBlockNbt(value)
  throw new Error(`Unsupported NBT value: ${value}`)
}

function createBlockNbt(object) {
  const compound = new NbtCompound()
  for (const [key, value] of Object.entries(object)) {
    compound.set(key, toNbtTag(value))
  }
  return compound
}

function createApi() {
  return {
    lodestone,
    Structure,
    BlockState,
    NbtByte,
    NbtCompound,
    NbtDouble,
    NbtFloat,
    NbtInt,
    NbtList,
    NbtLong,
    NbtShort,
    NbtString,
    createStructure: size => new Structure(normalizeSize(size)),
    normalizeBlock,
    setBlock,
    fill,
    hollowBox,
    line,
    sphere,
    cylinder,
    createBlockNbt,
  }
}


export { createApi };
