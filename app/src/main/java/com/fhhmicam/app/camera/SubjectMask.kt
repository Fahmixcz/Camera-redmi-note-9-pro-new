package com.fhhmicam.app.camera

import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Separates the subject from its background without a neural network: a shape guess (head and torso under a
 * face, otherwise an oval at the focus point) is corrected by which colours occur inside and outside it.
 */
object SubjectMask {
    /** How much each pixel is expected to belong to the subject, from the geometry alone. */
    fun prior(width: Int, height: Int, face: Subject?, x: Float, y: Float): FloatArray = FloatArray(width * height) {
        val u = (it % width + 0.5f) / width
        val v = (it / width + 0.5f) / height
        fun oval(cx: Float, cy: Float, rx: Float, ry: Float): Float {
            val d = sqrt(((u - cx) / rx) * ((u - cx) / rx) + ((v - cy) / ry) * ((v - cy) / ry))
            return ((1.45f - d) / 0.9f).coerceIn(0f, 1f)
        }
        val shape = if (face == null) {
            oval(x, y, 0.28f, 0.3f)
        } else {
            val head = oval(face.x, face.y, face.width * 0.7f, face.height * 0.75f)
            // Shoulders widen below the chin and run to the bottom edge.
            val below = (v - face.y - face.height * 0.55f) / face.height
            val half = face.width * (0.55f + below.coerceIn(0f, 1f) * 0.9f)
            val torso = if (below > 0) ((half * 1.35f - abs(u - face.x)) / (half * 0.7f)).coerceIn(0f, 1f) else 0f
            maxOf(head, torso)
        }
        0.04f + 0.92f * shape
    }

    /** [pixels] are ARGB, top row first. Returns 0 (background) to 1 (subject). */
    fun refine(pixels: IntArray, width: Int, height: Int, prior: FloatArray): FloatArray {
        val bins = IntArray(pixels.size) {
            val c = pixels[it]
            (c shr 21 and 7 shl 6) or (c shr 13 and 7 shl 3) or (c shr 5 and 7)
        }
        var mask = prior
        repeat(3) {
            val inside = FloatArray(512)
            val outside = FloatArray(512)
            var insideTotal = 1f
            var outsideTotal = 1f
            for (i in bins.indices) {
                inside[bins[i]] += mask[i]
                outside[bins[i]] += 1 - mask[i]
                insideTotal += mask[i]
                outsideTotal += 1 - mask[i]
            }
            mask = FloatArray(bins.size) {
                val yes = prior[it] * (inside[bins[it]] + 0.01f) / insideTotal
                val no = (1 - prior[it]) * (outside[bins[it]] + 0.01f) / outsideTotal
                yes / (yes + no)
            }
        }
        return blur(connected(mask, prior, width, height), width, height)
    }

    /** Drops look-alike patches that do not touch the core of the subject. */
    private fun connected(mask: FloatArray, prior: FloatArray, width: Int, height: Int): FloatArray {
        val kept = BooleanArray(mask.size)
        val queue = IntArray(mask.size)
        var end = 0
        fun visit(i: Int) {
            if (!kept[i] && mask[i] > 0.5f) {
                kept[i] = true
                queue[end++] = i
            }
        }
        for (i in mask.indices) if (prior[i] > 0.9f) visit(i)
        var next = 0
        while (next < end) {
            val i = queue[next++]
            if (i % width > 0) visit(i - 1)
            if (i % width < width - 1) visit(i + 1)
            if (i >= width) visit(i - width)
            if (i < mask.size - width) visit(i + width)
        }
        return FloatArray(mask.size) { if (kept[it]) mask[it] else minOf(mask[it], 0.2f) }
    }

    private fun blur(mask: FloatArray, width: Int, height: Int) = FloatArray(mask.size) {
        val x = it % width
        val y = it / width
        var sum = 0f
        for (dy in -1..1) for (dx in -1..1) {
            sum += mask[(y + dy).coerceIn(0, height - 1) * width + (x + dx).coerceIn(0, width - 1)]
        }
        sum / 9
    }
}

/**
 * The shift that best lines [next] up with [reference], both luma planes, searched up to [range] pixels.
 * Drawing [next] moved by the result puts it on top of [reference].
 */
fun alignment(reference: IntArray, next: IntArray, width: Int, height: Int, range: Int): Pair<Int, Int> {
    var best = 0 to 0
    var bestError = Long.MAX_VALUE
    for (dy in -range..range) for (dx in -range..range) {
        var error = 0L
        for (y in range until height - range step 2) for (x in range until width - range step 2) {
            error += abs(reference[y * width + x] - next[(y - dy) * width + x - dx])
        }
        // Ties go to the smaller shift, so flat scenes stay put.
        error = error * 64 + abs(dx) + abs(dy)
        if (error < bestError) {
            bestError = error
            best = dx to dy
        }
    }
    return best
}
