package ru.hollowhorizon.hollowengine.client.models.internal.weld

import ru.hollowhorizon.hollowengine.client.models.internal.Primitive
import ru.hollowhorizon.hollowengine.common.models.MeshWeldMode
import ru.hollowhorizon.hollowengine.common.utils.math.*
import kotlin.math.floor

private const val SEAM_EPSILON = 1e-4f
private const val PLANE_EPSILON = 1e-5f
private const val WEIGHT_EPSILON = 1e-5f
private const val MAX_WELD_TRIANGLES = 65_536

/**
 * Builds a GPU-skinned [Primitive] from a rigid [Primitive] and one or more [WeldBinding]s,
 * slicing triangles along smooth bend zones, removing internal seam caps, and assigning
 * synthetic joint weights for [WeldPoseEvaluator].
 */
internal object WeldMesh {
    private data class Vertex(val pos: Vec3f, val uv: Vec2f, val normal: Vec3f)
    private data class Triangle(val a: Vertex, val b: Vertex, val c: Vertex)

    fun build(source: Primitive, bindings: List<WeldBinding>, totalJoints: Int): Primitive? {
        if (bindings.isEmpty() || source.hasSkinning) return null
        val surface = source.texturedSurface ?: return null
        val elements = source.indices ?: IntArray(surface.positions.size) { it }
        if (elements.size < 3 || elements.size % 3 != 0) return null

        var triangles = extractTriangles(surface.positions, surface.uv, elements, bindings) ?: return null
        if (triangles.isEmpty()) return null

        for (binding in bindings) {
            val joint = binding.joint
            if (joint.faceMax > joint.seamCoord + PLANE_EPSILON) {
                triangles = clipToHalfSpace(triangles, joint.seamAxis, joint.seamCoord) ?: return null
            } else if (joint.seamCoord > joint.faceMax + PLANE_EPSILON) {
                triangles = snapSeamFace(triangles, joint.seamAxis, joint.faceMax, joint.seamCoord)
            }
        }
        if (triangles.isEmpty()) return null

        for (binding in bindings) {
            if (binding.spec.mode != MeshWeldMode.SMOOTH) continue
            val joint = binding.joint
            val segments = binding.spec.segments
            for (k in 1..segments) {
                val planeDist = joint.seamCoord - (k.toFloat() / segments.toFloat()) * joint.zoneLength
                triangles = sliceByPlane(triangles, joint.seamAxis, planeDist) ?: return null
            }
        }

        val vertexCount = triangles.size * 3
        val positions = Array(vertexCount) { Vec3f.ZERO }
        val normals = Array(vertexCount) { Vec3f.Y_AXIS }
        val uvs = Array(vertexCount) { Vec2f.ZERO }
        val joints = Array(vertexCount) { Vec4i(0, 0, 0, 0) }
        val weights = Array(vertexCount) { Vec4f(1f, 0f, 0f, 0f) }
        val indices = IntArray(vertexCount) { it }

        val multiWeld = bindings.size > 1
        var outIndex = 0
        for (tri in triangles) {
            for (v in arrayOf(tri.a, tri.b, tri.c)) {
                positions[outIndex] = v.pos
                normals[outIndex] = v.normal
                uvs[outIndex] = v.uv
                assignSkinWeights(v.pos, bindings, multiWeld, outIndex, joints, weights)
                outIndex++
            }
        }

        return Primitive(
            positions = positions,
            normals = normals,
            texCoords = uvs,
            indices = indices,
            material = source.material,
            joints = joints,
            jointWeights = weights,
            retainSurface = false,
        ).also { it.jointCount = totalJoints }
    }

    private fun extractTriangles(
        positions: Array<Vec3f>,
        uvs: Array<Vec2f>,
        elements: IntArray,
        bindings: List<WeldBinding>,
    ): List<Triangle>? {
        val result = ArrayList<Triangle>(elements.size / 3)
        val tmpNormal = MutableVec3f()
        for (i in elements.indices step 3) {
            val i0 = elements[i]
            val i1 = elements[i + 1]
            val i2 = elements[i + 2]
            if (i0 !in positions.indices || i1 !in positions.indices || i2 !in positions.indices) return null
            if (i0 !in uvs.indices || i1 !in uvs.indices || i2 !in uvs.indices) return null

            val p0 = positions[i0]
            val p1 = positions[i1]
            val p2 = positions[i2]
            (p1 - p0).cross(p2 - p0, tmpNormal)
            if (tmpNormal.sqrLength() < 1e-12f) continue
            tmpNormal.norm()
            val normal = Vec3f(tmpNormal.x, tmpNormal.y, tmpNormal.z)

            if (isInternalSeamCap(p0, p1, p2, normal, bindings)) continue

            result += Triangle(
                Vertex(p0, uvs[i0], normal),
                Vertex(p1, uvs[i1], normal),
                Vertex(p2, uvs[i2], normal),
            )
        }
        return result
    }

    private fun isInternalSeamCap(
        p0: Vec3f,
        p1: Vec3f,
        p2: Vec3f,
        normal: Vec3f,
        bindings: List<WeldBinding>,
    ): Boolean {
        for (binding in bindings) {
            val joint = binding.joint
            if (joint.ownLength <= SEAM_EPSILON * 4f) continue
            if ((normal dot joint.seamAxis) <= 0.99f) continue
            val threshold = joint.faceMax - SEAM_EPSILON
            if ((p0 dot joint.seamAxis) >= threshold && (p1 dot joint.seamAxis) >= threshold && (p2 dot joint.seamAxis) >= threshold) {
                return true
            }
        }
        return false
    }

    private fun clipToHalfSpace(
        triangles: List<Triangle>,
        normal: Vec3f,
        planeDist: Float,
    ): List<Triangle>? {
        val output = ArrayList<Triangle>(triangles.size)
        for (tri in triangles) {
            val d0 = (tri.a.pos dot normal) - planeDist
            val d1 = (tri.b.pos dot normal) - planeDist
            val d2 = (tri.c.pos dot normal) - planeDist
            val s0 = side(d0)
            val s1 = side(d1)
            val s2 = side(d2)
            if (s0 > 0 && s1 > 0 && s2 > 0) continue
            if (s0 <= 0 && s1 <= 0 && s2 <= 0) {
                output += tri
                continue
            }
            val verts = arrayOf(tri.a, tri.b, tri.c)
            val dists = floatArrayOf(d0, d1, d2)
            val kept = ArrayList<Vertex>(4)
            for (i in 0 until 3) {
                val curr = verts[i]
                val next = verts[(i + 1) % 3]
                val dc = dists[i]
                val dn = dists[(i + 1) % 3]
                val sc = side(dc)
                val sn = side(dn)
                if (sc <= 0) kept += curr
                if ((sc > 0 && sn < 0) || (sc < 0 && sn > 0)) {
                    kept += lerp(curr, next, dc / (dc - dn))
                }
            }
            emitFan(kept, output)
            if (output.size > MAX_WELD_TRIANGLES) return null
        }
        return output
    }

    private fun snapSeamFace(
        triangles: List<Triangle>,
        normal: Vec3f,
        fromCoord: Float,
        toCoord: Float,
    ): List<Triangle> {
        val shift = toCoord - fromCoord
        fun snap(v: Vertex): Vertex {
            if ((v.pos dot normal) < fromCoord - SEAM_EPSILON) return v
            return v.copy(
                pos = Vec3f(
                    v.pos.x + shift * normal.x,
                    v.pos.y + shift * normal.y,
                    v.pos.z + shift * normal.z,
                ),
            )
        }
        return triangles.map { Triangle(snap(it.a), snap(it.b), snap(it.c)) }
    }

    private fun sliceByPlane(
        triangles: List<Triangle>,
        normal: Vec3f,
        planeDist: Float,
    ): List<Triangle>? {
        val output = ArrayList<Triangle>(triangles.size)
        for (tri in triangles) {
            val d0 = (tri.a.pos dot normal) - planeDist
            val d1 = (tri.b.pos dot normal) - planeDist
            val d2 = (tri.c.pos dot normal) - planeDist

            val s0 = side(d0)
            val s1 = side(d1)
            val s2 = side(d2)

            if ((s0 >= 0 && s1 >= 0 && s2 >= 0) || (s0 <= 0 && s1 <= 0 && s2 <= 0)) {
                output += tri
                continue
            }

            splitTriangle(tri, d0, d1, d2, output)
            if (output.size > MAX_WELD_TRIANGLES) return null
        }
        return output
    }

    private fun splitTriangle(
        tri: Triangle,
        d0: Float,
        d1: Float,
        d2: Float,
        output: MutableList<Triangle>,
    ) {
        val verts = arrayOf(tri.a, tri.b, tri.c)
        val dists = floatArrayOf(d0, d1, d2)

        val front = ArrayList<Vertex>(4)
        val back = ArrayList<Vertex>(4)

        for (i in 0 until 3) {
            val curr = verts[i]
            val next = verts[(i + 1) % 3]
            val dc = dists[i]
            val dn = dists[(i + 1) % 3]
            val sc = side(dc)
            val sn = side(dn)

            if (sc >= 0) front += curr
            if (sc <= 0) back += curr

            if ((sc > 0 && sn < 0) || (sc < 0 && sn > 0)) {
                val t = dc / (dc - dn)
                val mid = lerp(curr, next, t)
                front += mid
                back += mid
            }
        }

        emitFan(front, output)
        emitFan(back, output)
    }

    private fun emitFan(poly: List<Vertex>, output: MutableList<Triangle>) {
        if (poly.size < 3) return
        val first = poly[0]
        for (i in 1 until poly.lastIndex) {
            output += Triangle(first, poly[i], poly[i + 1])
        }
    }

    private fun side(dist: Float): Int = when {
        dist > PLANE_EPSILON -> 1
        dist < -PLANE_EPSILON -> -1
        else -> 0
    }

    private fun lerp(a: Vertex, b: Vertex, t: Float): Vertex {
        val inv = 1f - t
        return Vertex(
            pos = Vec3f(
                a.pos.x * inv + b.pos.x * t,
                a.pos.y * inv + b.pos.y * t,
                a.pos.z * inv + b.pos.z * t,
            ),
            uv = Vec2f(
                a.uv.x * inv + b.uv.x * t,
                a.uv.y * inv + b.uv.y * t,
            ),
            normal = a.normal,
        )
    }

    private fun assignSkinWeights(
        pos: Vec3f,
        bindings: List<WeldBinding>,
        multiWeld: Boolean,
        index: Int,
        outJoints: Array<Vec4i>,
        outWeights: Array<Vec4f>,
    ) {
        val ids = IntArray(4)
        val wts = FloatArray(4)
        var count = 0
        var totalNonRigid = 0f

        fun addInfluence(jointId: Int, weight: Float) {
            if (weight <= WEIGHT_EPSILON) return
            for (i in 0 until count) {
                if (ids[i] == jointId) {
                    wts[i] += weight
                    return
                }
            }
            if (count < 4) {
                ids[count] = jointId
                wts[count] = weight
                count++
            } else {
                var minIdx = 0
                for (i in 1 until 4) if (wts[i] < wts[minIdx]) minIdx = i
                if (weight > wts[minIdx]) {
                    ids[minIdx] = jointId
                    wts[minIdx] = weight
                }
            }
        }

        for (binding in bindings) {
            val joint = binding.joint
            val proj = pos dot joint.seamAxis
            when (binding.spec.mode) {
                MeshWeldMode.SHARP -> {
                    val seam = joint.seamCoord
                    val start = if (multiWeld) (joint.faceMin + seam) * 0.5f else joint.faceMin
                    val span = (seam - start).coerceAtLeast(SEAM_EPSILON)
                    val u = ((proj - start) / span).coerceIn(0f, 1f)
                    if (u > WEIGHT_EPSILON) {
                        addInfluence(binding.firstJointIndex, u)
                        totalNonRigid += u
                    }
                }

                MeshWeldMode.SMOOTH -> {
                    val distFromSeam = joint.seamCoord - proj
                    if (distFromSeam <= 0f) {
                        addInfluence(binding.firstJointIndex, 1f)
                        totalNonRigid += 1f
                    } else if (distFromSeam < joint.zoneLength) {
                        val segments = binding.spec.segments
                        val f = (distFromSeam / joint.zoneLength) * segments
                        val k0 = floor(f).toInt().coerceIn(0, segments - 1)
                        val frac = (f - k0).coerceIn(0f, 1f)
                        val w0 = 1f - frac
                        addInfluence(binding.firstJointIndex + k0, w0)
                        totalNonRigid += w0
                        if (k0 + 1 < segments && frac > WEIGHT_EPSILON) {
                            addInfluence(binding.firstJointIndex + k0 + 1, frac)
                            totalNonRigid += frac
                        }
                    }
                }
            }
        }

        val rigidWeight = (1f - totalNonRigid).coerceAtLeast(0f)
        if (rigidWeight > WEIGHT_EPSILON || count == 0) {
            addInfluence(0, if (count == 0) 1f else rigidWeight)
        }

        var sum = 0f
        for (i in 0 until count) sum += wts[i]
        val invSum = if (sum > WEIGHT_EPSILON) 1f / sum else 1f
        outJoints[index] = Vec4i(ids[0], ids[1], ids[2], ids[3])
        outWeights[index] = Vec4f(wts[0] * invSum, wts[1] * invSum, wts[2] * invSum, wts[3] * invSum)
    }
}
