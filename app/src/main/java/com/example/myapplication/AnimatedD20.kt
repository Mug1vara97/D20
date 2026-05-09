package com.example.myapplication

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.dp
import com.example.myapplication.d20.D20Mesh
import com.example.myapplication.d20.Quaternion
import com.example.myapplication.d20.Vec3
import com.example.myapplication.d20.slerp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt
import kotlin.random.Random

private const val CameraZ = 5.95f
private val FaceColorPrimary = Color(0xFFD7263D)
private val FaceColorSecondary = Color(0xFFB11226)
private val FaceColorTertiary = Color(0xFF7F0F1E)
private val FaceEdgeColor = Color(0xFFFFC857)
private val FaceNumberColor = Color(0xFFFFF4CF)
private val NeonFaceColorPrimary = Color(0xFF7D2AE8)
private val NeonFaceColorSecondary = Color(0xFF5C1CB0)
private val NeonFaceColorTertiary = Color(0xFF40106E)
private val NeonFaceEdgeColor = Color(0xFF96FF00)
private val NeonFaceNumberColor = Color(0xFFE8FFBE)

private fun smoother(t: Float): Float {
    val c = t.coerceIn(0f, 1f)
    return c * c * (3f - 2f * c)
}

@Composable
fun AnimatedD20(
    isShaking: Boolean,
    lastRoll: Int,
    rollCount: Int,
    impulseAccumulator: MutableFloatState,
    settleLandPending: MutableState<Boolean>,
    modifier: Modifier = Modifier
) {
    var physicsQuat by remember { mutableStateOf(Quaternion.Identity) }
    var omega by remember { mutableStateOf(Vec3(0f, 0f, 0f)) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    var velocity by remember { mutableStateOf(Offset.Zero) }
    var arenaWidth by remember { mutableFloatStateOf(1f) }
    var arenaHeight by remember { mutableFloatStateOf(1f) }

    var landT by remember { mutableFloatStateOf(1f) }
    val landDurationSec = 0.62f

    val shakeState = rememberUpdatedState(isShaking)
    val rollState = rememberUpdatedState(lastRoll)
    val paletteBlock = (rollCount / 10) % 2
    val useNeonPalette = paletteBlock == 1
    val facePrimary = if (useNeonPalette) NeonFaceColorPrimary else FaceColorPrimary
    val faceSecondary = if (useNeonPalette) NeonFaceColorSecondary else FaceColorSecondary
    val faceTertiary = if (useNeonPalette) NeonFaceColorTertiary else FaceColorTertiary
    val faceEdge = if (useNeonPalette) NeonFaceEdgeColor else FaceEdgeColor
    val labelColorArgb = (if (useNeonPalette) NeonFaceNumberColor else FaceNumberColor).toArgb()

    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        Canvas(modifier = Modifier
            .fillMaxWidth()
            .height(460.dp)
            .onSizeChanged { size ->
                arenaWidth = size.width.toFloat().coerceAtLeast(1f)
                arenaHeight = size.height.toFloat().coerceAtLeast(1f)
            }) {
            val qw = size.width.coerceAtLeast(1f)
            val qh = size.height.coerceAtLeast(1f)
            drawD20Faces(
                quat = physicsQuat,
                centerOffset = offset,
                lightDir = normalizeLight(Vec3(-0.42f, -0.74f, 0.92f)),
                facePrimaryColor = facePrimary,
                faceSecondaryColor = faceSecondary,
                faceTertiaryColor = faceTertiary,
                edgeColor = faceEdge,
                labelColorArgb = labelColorArgb,
                drawScopeWidthPx = qw,
                drawScopeHeightPx = qh
            )
        }

    }

    LaunchedEffect(Unit) {
        var prevMs = -1L

        fun stepPhysics(dtSeconds: Float) {
            val sh = shakeState.value
            val imp = impulseAccumulator.floatValue.coerceAtLeast(0f)
            impulseAccumulator.floatValue = imp * 0.82f

            if (imp > 0.15f && sh) {
                repeat(3) {
                    omega += randomTangent(omega).cross(omega.normalizeOrZero()).normalizeOrZero().times(Random.nextFloat() * imp * 2.8f + imp * 0.6f)
                }
                val bump = Vec3(Random.nextFloat() - 0.5f, Random.nextFloat() - 0.5f, Random.nextFloat() - 0.5f).normalizeOrZero().times(
                    imp * Random.nextFloat() * 14f + imp * 5f
                )
                omega += bump

                val translationalKick = imp.coerceIn(0f, 14f)
                velocity = Offset(
                    velocity.x + (Random.nextFloat() - 0.5f) * translationalKick * 220f,
                    velocity.y + (Random.nextFloat() - 0.5f) * translationalKick * 320f
                )
            }

            var o = omega.safeFinite()
            var v = velocity
            var p = offset

            val drag = when {
                sh -> 0.987f
                rollState.value > 0 -> 0.95f
                else -> 0.9f
            }
            o *= drag
            val linearDrag = when {
                sh -> 0.985f
                rollState.value > 0 -> 0.955f
                else -> 0.92f
            }
            v = Offset(v.x * linearDrag, v.y * linearDrag)

            // Bring cube back to center when action is over.
            if (!sh && rollState.value <= 0) {
                v = Offset(v.x - p.x * 0.085f, v.y - p.y * 0.085f)
            }

            val maxW = if (sh) 48f else 8f
            var len = sqrt(o.lengthSquared())
            if (!len.isFinite()) {
                o = Vec3(0f, 0f, 0f)
                len = 0f
            } else if (len > maxW) {
                o = o * (maxW / len)
                len = sqrt(o.lengthSquared())
            }
            if (!sh && len < 0.025f) {
                o = Vec3(0f, 0f, 0f)
                len = 0f
            }

            val spin = len * dtSeconds
            if (spin > 1e-5f) {
                val axis = if (len > 1e-4f) o * (1f / len) else Vec3(0f, 1f, 0f)
                val dq = Quaternion.fromAxisAngle(axis, spin)
                physicsQuat = (physicsQuat.times(dq)).normalize()
            }

            p = Offset(
                x = p.x + v.x * dtSeconds,
                y = p.y + v.y * dtSeconds
            )

            // Collision is computed from the cube center + approximate visual radius.
            // This prevents "air bounces" when canvas is shorter than expected.
            val collisionRadius = min(arenaWidth, arenaHeight) * 0.18f
            val halfW = (arenaWidth * 0.5f - collisionRadius).coerceAtLeast(0f)
            val halfH = (arenaHeight * 0.5f - collisionRadius).coerceAtLeast(0f)

            if (halfW > 0f && p.x > halfW && v.x > 0f) {
                p = Offset(halfW, p.y)
                v = Offset(-kotlin.math.abs(v.x) * 0.82f, v.y)
                o += Vec3(0f, 0.75f, 0.25f)
            } else if (halfW > 0f && p.x < -halfW && v.x < 0f) {
                p = Offset(-halfW, p.y)
                v = Offset(kotlin.math.abs(v.x) * 0.82f, v.y)
                o += Vec3(0f, -0.75f, -0.25f)
            }
            if (halfH > 0f && p.y > halfH && v.y > 0f) {
                p = Offset(p.x, halfH)
                v = Offset(v.x, -kotlin.math.abs(v.y) * 0.82f)
                o += Vec3(0.8f, 0.1f, -0.3f)
            } else if (halfH > 0f && p.y < -halfH && v.y < 0f) {
                p = Offset(p.x, -halfH)
                v = Offset(v.x, kotlin.math.abs(v.y) * 0.82f)
                o += Vec3(-0.8f, -0.1f, 0.3f)
            }

            omega = o.safeFinite()
            offset = p
            velocity = v
        }

        while (true) {
            withFrameMillis { ms ->
                if (prevMs < 0L) {
                    prevMs = ms
                }
                val dt = max(0.001f, min(0.05f, (ms - prevMs) / 1000f))
                prevMs = ms

                if (shakeState.value) {
                    landT = 1f
                    stepPhysics(dt)
                } else if (rollState.value > 0) {
                    if (settleLandPending.value) {
                        landT = 0f
                        settleLandPending.value = false
                    }
                    // Keep physical continuity: first continue inertial spin,
                    // then progressively "magnetize" orientation to the rolled face.
                    stepPhysics(dt)
                    landT = min(1f, landT + dt / landDurationSec)
                    val target = D20Mesh.targetQuaternionFor(rollState.value)
                    val blendStrength = 1f - kotlin.math.exp((-2.1f - 5.3f * smoother(landT)) * dt)
                    var oriented = slerp(physicsQuat, target, blendStrength)
                    if (landT > 0.9f) {
                        val tail = ((landT - 0.9f) / 0.1f).coerceIn(0f, 1f)
                        val tailRemain = 1f - smoother(tail)
                        val twist = Quaternion.fromAxisAngle(Vec3(0f, 0f, 1f), 0.44f * tailRemain)
                        oriented = twist.times(oriented).normalize()
                    }
                    physicsQuat = oriented
                    omega *= 0.94f
                    velocity = Offset(velocity.x * 0.96f, velocity.y * 0.96f)

                    // Magical settle: after the roll is known, the die recenters itself.
                    val settle = smoother(landT)
                    velocity = Offset(
                        x = velocity.x - offset.x * (0.06f + 0.34f * settle),
                        y = velocity.y - offset.y * (0.06f + 0.34f * settle)
                    )
                    offset = Offset(
                        x = offset.x * (0.95f - 0.35f * settle),
                        y = offset.y * (0.95f - 0.35f * settle)
                    )

                    val aligned = quaternionAlignment(physicsQuat, target) > 0.9993f
                    val almostStill = sqrt(omega.lengthSquared()) < 0.055f
                    if (landT >= 1f && aligned && almostStill) {
                        physicsQuat = target
                        omega = Vec3(0f, 0f, 0f)
                        velocity = Offset(0f, 0f)
                        offset = Offset.Zero
                    }
                } else {
                    landT = 1f
                    stepPhysics(dt)
                    offset = Offset(offset.x * 0.92f, offset.y * 0.92f)
                    velocity = Offset(velocity.x * 0.9f, velocity.y * 0.9f)
                }
            }
        }
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawD20Faces(
    quat: Quaternion,
    centerOffset: Offset,
    lightDir: Vec3,
    facePrimaryColor: Color,
    faceSecondaryColor: Color,
    faceTertiaryColor: Color,
    edgeColor: Color,
    labelColorArgb: Int,
    drawScopeWidthPx: Float,
    drawScopeHeightPx: Float
) {
    val camDir = Vec3(0f, 0f, 1f)
    val scale = min(drawScopeWidthPx, drawScopeHeightPx) * 0.56f

    data class Tri(
        val id: Int,
        val p0: Offset,
        val p1: Offset,
        val p2: Offset,
        val avgZ: Float,
        val ndot: Float,
        val shade: Float,
        val labX: Float,
        val labY: Float
    )

    val tris = D20Mesh.faces.mapNotNull { face ->
        val v0m = D20Mesh.vertices[face.i0]
        val v1m = D20Mesh.vertices[face.i1]
        val v2m = D20Mesh.vertices[face.i2]
        val w0 = quat.rotate(v0m)
        val w1 = quat.rotate(v1m)
        val w2 = quat.rotate(v2m)
        val n = quat.rotate(face.normalModel).normalize()
        val c = quat.rotate(face.centroidModel)

        if (n.dot(camDir) <= 0.04f) return@mapNotNull null

        val p0 = project(w0, drawScopeWidthPx, drawScopeHeightPx, scale, centerOffset) ?: return@mapNotNull null
        val p1 = project(w1, drawScopeWidthPx, drawScopeHeightPx, scale, centerOffset) ?: return@mapNotNull null
        val p2 = project(w2, drawScopeWidthPx, drawScopeHeightPx, scale, centerOffset) ?: return@mapNotNull null

        val avgZ = (w0.z + w1.z + w2.z) / 3f
        val shade = max(0f, n.dot(lightDir)).coerceIn(0f, 1f)
        val lp = project(c, drawScopeWidthPx, drawScopeHeightPx, scale, centerOffset) ?: return@mapNotNull null

        Tri(
            id = face.id,
            p0 = p0,
            p1 = p1,
            p2 = p2,
            avgZ = avgZ,
            ndot = n.dot(camDir),
            shade = shade,
            labX = lp.x,
            labY = lp.y
        )
    }.sortedBy { it.avgZ }

    for (t in tris) {
        val base = when (t.id % 3) {
            0 -> facePrimaryColor
            1 -> faceSecondaryColor
            else -> faceTertiaryColor
        }
        val lit = (0.26f + 0.74f * t.shade) * (0.9f + 0.1f * t.ndot.coerceIn(0f, 1f))
        val color = Color(
            red = (base.red * lit).coerceIn(0f, 1f),
            green = (base.green * lit).coerceIn(0f, 1f),
            blue = (base.blue * lit).coerceIn(0f, 1f),
            alpha = 1f
        )
        val path = Path().apply {
            moveTo(t.p0.x, t.p0.y)
            lineTo(t.p1.x, t.p1.y)
            lineTo(t.p2.x, t.p2.y)
            close()
        }
        drawPath(path, color, style = Fill)
        drawPath(
            path,
            Color(
                red = edgeColor.red,
                green = edgeColor.green,
                blue = edgeColor.blue,
                alpha = 0.62f
            ),
            style = Stroke(width = 1.6f)
        )
    }

    val paint = android.graphics.Paint().apply {
        isAntiAlias = true
        color = labelColorArgb
        textAlign = android.graphics.Paint.Align.CENTER
        textSize = min(drawScopeWidthPx, drawScopeHeightPx) * 0.048f
        typeface = android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
    }
    val maxTextSize = min(drawScopeWidthPx, drawScopeHeightPx) * 0.048f
    val minTextSize = maxTextSize * 0.42f

    val native = drawContext.canvas.nativeCanvas
    for (t in tris) {
        if (t.ndot < 0.3f) continue
        val text = "${t.id}"
        val fittedSize = fitLabelSizeInsideTriangle(
            paint = paint,
            text = text,
            p0 = t.p0,
            p1 = t.p1,
            p2 = t.p2,
            cx = t.labX,
            cy = t.labY,
            maxTextSize = maxTextSize,
            minTextSize = minTextSize
        )
        if (fittedSize <= 0f) continue

        paint.textSize = fittedSize
        val ascent = kotlin.math.abs(paint.ascent())
        val desc = kotlin.math.abs(paint.descent())
        val y = t.labY + (ascent - desc) / 2f
        native.drawText(text, t.labX, y, paint)
    }
}

private fun project(v: Vec3, w: Float, h: Float, scale: Float, centerOffset: Offset): Offset? {
    val denom = CameraZ - v.z
    if (denom < 0.08f) return null
    val x = v.x * scale / denom + w * 0.5f + centerOffset.x
    val y = -v.y * scale / denom + h * 0.5f + centerOffset.y
    return Offset(x, y)
}

private fun normalizeLight(v: Vec3): Vec3 = v.normalize()

private fun quaternionAlignment(a: Quaternion, b: Quaternion): Float {
    val dot = a.x * b.x + a.y * b.y + a.z * b.z + a.w * b.w
    return kotlin.math.abs(dot.coerceIn(-1f, 1f))
}

private fun fitLabelSizeInsideTriangle(
    paint: android.graphics.Paint,
    text: String,
    p0: Offset,
    p1: Offset,
    p2: Offset,
    cx: Float,
    cy: Float,
    maxTextSize: Float,
    minTextSize: Float
): Float {
    var size = maxTextSize
    repeat(9) {
        paint.textSize = size
        val textWidth = paint.measureText(text)
        val ascent = kotlin.math.abs(paint.ascent())
        val desc = kotlin.math.abs(paint.descent())
        val textHeight = ascent + desc

        val halfW = textWidth * 0.55f
        val halfH = textHeight * 0.45f

        val cornersInside = pointInTriangle(cx - halfW, cy - halfH, p0, p1, p2) &&
            pointInTriangle(cx + halfW, cy - halfH, p0, p1, p2) &&
            pointInTriangle(cx - halfW, cy + halfH, p0, p1, p2) &&
            pointInTriangle(cx + halfW, cy + halfH, p0, p1, p2)
        if (cornersInside) return size
        size *= 0.86f
        if (size < minTextSize) return 0f
    }
    return 0f
}

private fun pointInTriangle(px: Float, py: Float, a: Offset, b: Offset, c: Offset): Boolean {
    val v0x = c.x - a.x
    val v0y = c.y - a.y
    val v1x = b.x - a.x
    val v1y = b.y - a.y
    val v2x = px - a.x
    val v2y = py - a.y

    val dot00 = v0x * v0x + v0y * v0y
    val dot01 = v0x * v1x + v0y * v1y
    val dot02 = v0x * v2x + v0y * v2y
    val dot11 = v1x * v1x + v1y * v1y
    val dot12 = v1x * v2x + v1y * v2y

    val denom = dot00 * dot11 - dot01 * dot01
    if (denom <= 1e-6f) return false
    val inv = 1f / denom
    val u = (dot11 * dot02 - dot01 * dot12) * inv
    val v = (dot00 * dot12 - dot01 * dot02) * inv
    return u >= 0f && v >= 0f && u + v <= 1f
}

private fun Vec3.normalizeOrZero(): Vec3 {
    val l = sqrt(lengthSquared())
    return if (l < 1e-6f) Vec3(0f, 1f, 0f) else this * (1f / l)
}

private fun Vec3.safeFinite(): Vec3 {
    return if (x.isFinite() && y.isFinite() && z.isFinite()) this else Vec3(0f, 0f, 0f)
}

private fun randomTangent(o: Vec3): Vec3 {
    val pivot = if (sqrt(o.lengthSquared()) < 1e-5f) {
        Vec3(0f, 1f, 0f)
    } else {
        o.normalize()
    }
    val scratch = Vec3(Random.nextFloat() - 0.5f, Random.nextFloat() - 0.5f, Random.nextFloat() - 0.5f).normalizeOrZero()
    val t = pivot.cross(scratch)
    val tl = sqrt(t.lengthSquared())
    return if (tl < 1e-6f) Vec3(1f, 0f, 0f).cross(pivot).normalizeOrZero()
    else t * (1f / tl)
}
