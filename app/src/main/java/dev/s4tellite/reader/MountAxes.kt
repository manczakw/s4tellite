package dev.s4tellite.reader

import kotlin.math.abs
import kotlin.math.sqrt

internal data class Vec3(val x: Float, val y: Float, val z: Float) {
    fun dot(other: Vec3) = x * other.x + y * other.y + z * other.z

    fun cross(other: Vec3) = Vec3(
        y * other.z - z * other.y,
        z * other.x - x * other.z,
        x * other.y - y * other.x
    )

    // Double intermediates keep normalization stable for any finite gravity scale.
    private val length get() = sqrt(x.toDouble() * x + y.toDouble() * y + z.toDouble() * z)
    val isUnit get() = abs(length - 1.0) <= 0.001

    fun normalized(): Vec3? {
        val n = length
        if (n == 0.0 || !n.isFinite()) return null
        return Vec3((x / n).toFloat(), (y / n).toFloat(), (z / n).toFloat())
    }
}

// Frozen in device coordinates. Reading a sensor vector along each axis is a dot product.
internal data class MountAxes(val right: Vec3, val forward: Vec3) {
    val up = right.cross(forward)

    // Apply just the shortest rotation from the saved vertical to the resting vertical.
    // This preserves the learned heading for a hinge adjustment with no swivel.
    fun levelled(vertical: Vec3): MountAxes? {
        val next = vertical.normalized() ?: return null
        val cosine = up.dot(next)
        if (cosine < MIN_LEVEL_COSINE) return null
        // For a vector perpendicular to up, Rodrigues' rotation simplifies to this projection.
        val k = right.dot(next) / (1f + cosine)
        val r = Vec3(
            right.x - k * (up.x + next.x),
            right.y - k * (up.y + next.y),
            right.z - k * (up.z + next.z)
        ).normalized() ?: return null
        return MountAxes(r, next.cross(r).normalized() ?: return null)
    }

    companion object {
        const val MIN_LEVEL_COSINE = 0.8660254f // More than 30° merits a new reference.
        val FLAT = MountAxes(Vec3(1f, 0f, 0f), Vec3(0f, 1f, 0f))

        // Gravity alone cannot determine yaw. Assume top forward when flat and back
        // forward when upright. Project that guess onto the plane normal to gravity.
        fun auto(up: Vec3): MountAxes? {
            val vertical = up.normalized() ?: return null
            val guess = if (abs(vertical.z) > 0.707107f) FLAT.forward else Vec3(0f, 0f, -1f)
            val right = guess.cross(vertical).normalized() ?: return null
            return MountAxes(right, vertical.cross(right).normalized() ?: return null)
        }

        // Android supplies a 3×3 row-major device-to-world rotation. Its second
        // column is the device top. Accept a first pose within 30° of face up.
        fun heading(matrix: FloatArray): Vec3? {
            if (!rotation(matrix) || matrix[8] < 0.8660254f || abs(matrix[7]) > 0.5f) return null
            return Vec3(matrix[1], matrix[4], 0f).normalized()
        }

        // The game rotation sensor's arbitrary yaw cancels between the two poses.
        // Multiply horizontal world vectors by the final matrix transpose exactly once.
        fun fromPose(heading: Vec3, matrix: FloatArray): MountAxes? {
            if (!rotation(matrix) || !heading.isUnit || abs(heading.z) > 0.001f) return null
            fun device(x: Float, y: Float) = Vec3(
                matrix[0] * x + matrix[3] * y,
                matrix[1] * x + matrix[4] * y,
                matrix[2] * x + matrix[5] * y
            )
            return restore(device(heading.y, -heading.x), device(heading.x, heading.y))
        }

        fun restore(right: Vec3, forward: Vec3): MountAxes? {
            if (!right.isUnit || !forward.isUnit || abs(right.dot(forward)) > 0.001f) return null
            val r = right.normalized() ?: return null
            val up = r.cross(forward)
            return MountAxes(r, up.cross(r).normalized() ?: return null)
        }

        private fun rotation(m: FloatArray): Boolean {
            if (m.size != 9) return false
            val x = Vec3(m[0], m[1], m[2])
            val y = Vec3(m[3], m[4], m[5])
            val z = Vec3(m[6], m[7], m[8])
            return x.isUnit && y.isUnit && z.isUnit &&
                abs(x.dot(y)) <= 0.001f && abs(y.dot(z)) <= 0.001f && abs(z.dot(x)) <= 0.001f &&
                x.cross(y).dot(z) > 0f
        }
    }
}
