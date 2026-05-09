package com.example.myapplication.d20

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

internal data class Vec3(val x: Float, val y: Float, val z: Float) {
    operator fun plus(o: Vec3) = Vec3(x + o.x, y + o.y, z + o.z)
    operator fun minus(o: Vec3) = Vec3(x - o.x, y - o.y, z - o.z)
    operator fun times(s: Float) = Vec3(x * s, y * s, z * s)

    fun dot(o: Vec3) = x * o.x + y * o.y + z * o.z

    fun cross(o: Vec3): Vec3 = Vec3(
        y * o.z - z * o.y,
        z * o.x - x * o.z,
        x * o.y - y * o.x
    )

    fun lengthSquared() = x * x + y * y + z * z

    fun normalize(): Vec3 {
        val l = sqrt(lengthSquared())
        require(l >= 1e-6f) { "normalize zero vector" }
        return this * (1f / l)
    }
}

/**
 * Rotation quaternion (qx, qy, qz, qw), Hamilton product, unit-length.
 */
internal data class Quaternion(val x: Float, val y: Float, val z: Float, val w: Float) {
    companion object {
        val Identity = Quaternion(0f, 0f, 0f, 1f)

        fun fromAxisAngle(axisUnnormalized: Vec3, radians: Float): Quaternion {
            if (!axisUnnormalized.x.isFinite() || !axisUnnormalized.y.isFinite() || !axisUnnormalized.z.isFinite()) {
                return Identity
            }
            if (!radians.isFinite() || kotlin.math.abs(radians) < 1e-7f) {
                return Identity
            }
            val axisLenSq = axisUnnormalized.lengthSquared()
            if (!axisLenSq.isFinite() || axisLenSq < 1e-12f) {
                return Identity
            }
            val ax = axisUnnormalized.normalize()
            val half = radians * 0.5f
            val sh = sin(half.toDouble()).toFloat()
            val ch = cos(half.toDouble()).toFloat()
            return Quaternion(ax.x * sh, ax.y * sh, ax.z * sh, ch).normalize()
        }

        /** Minimal rotation taking [from] to [to] (both should be unit vectors). */
        fun betweenUnitVectors(from: Vec3, to: Vec3): Quaternion {
            val axis = from.cross(to)
            val len = axis.lengthSquared()
            if (len < 1e-10f) {
                val d = from.dot(to)
                return if (d > 0f) Identity
                else {
                    val ortho = if (kotlin.math.abs(from.x) < 0.9f) {
                        Vec3(1f, 0f, 0f).cross(from).normalize()
                    } else {
                        Vec3(0f, 1f, 0f).cross(from).normalize()
                    }
                    fromAxisAngle(ortho, PI.toFloat())
                }
            }
            val a = axis.normalize()
            val angle = kotlin.math.acos(from.dot(to).coerceIn(-1f, 1f))
            return fromAxisAngle(a, angle)
        }
    }

    fun normalize(): Quaternion {
        val n = sqrt(x * x + y * y + z * z + w * w).coerceAtLeast(1e-8f)
        return Quaternion(x / n, y / n, z / n, w / n)
    }

    fun times(o: Quaternion): Quaternion = Quaternion(
        w * o.x + x * o.w + y * o.z - z * o.y,
        w * o.y - x * o.z + y * o.w + z * o.x,
        w * o.z + x * o.y - y * o.x + z * o.w,
        w * o.w - x * o.x - y * o.y - z * o.z
    )

    fun conjugate() = Quaternion(-x, -y, -z, w)

    /** Applies this unit quaternion to [v] (rotation from model to world). */
    fun rotate(v: Vec3): Vec3 {
        val r = Vec3(x, y, z)
        val a = r.cross(v) + v * w
        return v + r.cross(a) * 2f
    }
}

internal fun slerp(a: Quaternion, b: Quaternion, t: Float): Quaternion {
    val tt = t.coerceIn(0f, 1f)
    var cosHalf = a.x * b.x + a.y * b.y + a.z * b.z + a.w * b.w
    var end = b
    var cosH = cosHalf
    if (cosHalf < 0f) {
        end = Quaternion(-b.x, -b.y, -b.z, -b.w)
        cosH = -cosHalf
    }
    if (cosH > 0.9995f) {
        return Quaternion(
            a.x + (end.x - a.x) * tt,
            a.y + (end.y - a.y) * tt,
            a.z + (end.z - a.z) * tt,
            a.w + (end.w - a.w) * tt
        ).normalize()
    }
    val omega = kotlin.math.acos(cosH.toDouble()).toFloat()
    val so = sin(omega.toDouble()).toFloat()
    val sinom = sin((1 - tt) * omega)
    val sino = sin(tt * omega)
    val inv = 1f / so.coerceAtLeast(1e-8f)
    return Quaternion(
        (a.x * sinom + end.x * sino) * inv,
        (a.y * sinom + end.y * sino) * inv,
        (a.z * sinom + end.z * sino) * inv,
        (a.w * sinom + end.w * sino) * inv
    )
}

internal data class Face(val id: Int, val indices: Triple<Int, Int, Int>) {
    val i0 get() = indices.first
    val i1 get() = indices.second
    val i2 get() = indices.third

    /** Outward-facing unit normal & centroid are precomputed once in model space. */
    lateinit var normalModel: Vec3

    lateinit var centroidModel: Vec3
    lateinit var orientToCamera: Quaternion
}

internal object D20Mesh {
    private val phi = ((1 + sqrt(5.0)) / 2).toFloat()

    val vertices: List<Vec3> = listOf(
        Vec3(-1f, phi, 0f), Vec3(1f, phi, 0f), Vec3(-1f, -phi, 0f), Vec3(1f, -phi, 0f),
        Vec3(0f, -1f, phi), Vec3(0f, 1f, phi), Vec3(0f, -1f, -phi), Vec3(0f, 1f, -phi),
        Vec3(phi, 0f, -1f), Vec3(phi, 0f, 1f), Vec3(-phi, 0f, -1f), Vec3(-phi, 0f, 1f)
    )

    private val triples = arrayOf(
        Triple(0, 11, 5), Triple(0, 5, 1), Triple(0, 1, 7), Triple(0, 7, 10), Triple(0, 10, 11),
        Triple(1, 5, 9), Triple(5, 11, 4), Triple(11, 10, 2), Triple(10, 7, 6), Triple(7, 1, 8),
        Triple(3, 9, 4), Triple(3, 4, 2), Triple(3, 2, 6), Triple(3, 6, 8), Triple(3, 8, 9),
        Triple(4, 9, 5), Triple(2, 4, 11), Triple(6, 2, 10), Triple(8, 6, 7), Triple(9, 8, 1)
    )

    val faces: List<Face> = triples.mapIndexed { index, triple ->
        val f = Face(id = index + 1, indices = triple)
        val va = vertices[f.i0]
        val vb = vertices[f.i1]
        val vc = vertices[f.i2]
        var n = (vb - va).cross(vc - va).normalize()
        val cen = va + vb + vc
        val c = cen * (1f / 3f)
        if (n.dot(c) < 0f) n = n * (-1f)
        f.normalModel = n
        f.centroidModel = c
        val towardCamera = Vec3(0f, 0f, 1f)
        f.orientToCamera = Quaternion.betweenUnitVectors(f.normalModel, towardCamera).normalize()
        f
    }

    /** Which face ids are opposite (sum labels = 21) on a canonically numbered handmade die varies;
     * visually we guarantee each face carries its numeric label.
     */
    fun targetQuaternionFor(faceId: Int): Quaternion {
        val face = faces.find { it.id == faceId } ?: error("Bad face")
        val extraSpin = Quaternion.fromAxisAngle(Vec3(0f, 0f, 1f), (faceId % 7) * 0.35f)
        return extraSpin.times(face.orientToCamera).normalize()
    }
}
