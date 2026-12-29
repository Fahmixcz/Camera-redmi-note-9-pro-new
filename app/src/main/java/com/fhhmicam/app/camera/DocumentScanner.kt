package com.fhhmicam.app.camera

import kotlin.math.abs

/**
 * Finds a sheet that is brighter than its surroundings. Returns its corners as x,y pairs in pixels,
 * ordered top-left, top-right, bottom-right, bottom-left, or null when nothing page-like is in view.
 */
fun findDocument(luma: IntArray, width: Int, height: Int): FloatArray? {
    val threshold = otsu(luma)
    val label = BooleanArray(luma.size)
    val stack = IntArray(luma.size)
    var best = IntArray(0)
    for (start in luma.indices) {
        if (label[start] || luma[start] <= threshold) continue
        var top = 0
        val members = mutableListOf<Int>()
        fun visit(i: Int) {
            if (!label[i] && luma[i] > threshold) {
                label[i] = true
                stack[top++] = i
            }
        }
        visit(start)
        while (top > 0) {
            val i = stack[--top]
            members += i
            if (i % width > 0) visit(i - 1)
            if (i % width < width - 1) visit(i + 1)
            if (i >= width) visit(i - width)
            if (i < luma.size - width) visit(i + width)
        }
        if (members.size > best.size) best = members.toIntArray()
    }
    if (best.size < luma.size * 0.15 || best.size > luma.size * 0.95) return null

    val topLeft = best.minBy { it % width + it / width }
    val bottomRight = best.maxBy { it % width + it / width }
    val topRight = best.maxBy { it % width - it / width }
    val bottomLeft = best.minBy { it % width - it / width }
    val corners = listOf(topLeft, topRight, bottomRight, bottomLeft)
        .flatMap { listOf((it % width).toFloat(), (it / width).toFloat()) }.toFloatArray()
    // A blob that does not fill its own quadrilateral is clutter, not a sheet.
    val area = quadArea(corners)
    return corners.takeIf { area > 0 && best.size / area in 0.75f..1.25f }
}

private fun quadArea(c: FloatArray): Float {
    var sum = 0f
    for (i in 0 until 4) {
        val j = (i + 1) % 4
        sum += c[2 * i] * c[2 * j + 1] - c[2 * j] * c[2 * i + 1]
    }
    return abs(sum) / 2
}

private fun otsu(luma: IntArray): Int {
    val histogram = IntArray(256)
    luma.forEach { histogram[it]++ }
    val total = luma.sumOf { it.toLong() }
    var below = 0
    var belowSum = 0L
    var bestVariance = 0.0
    var threshold = 255
    for (level in 0 until 255) {
        below += histogram[level]
        belowSum += level.toLong() * histogram[level]
        val above = luma.size - below
        if (below == 0 || above == 0) continue
        val gap = belowSum.toDouble() / below - (total - belowSum).toDouble() / above
        val variance = gap * gap * below * above
        if (variance > bestVariance) {
            bestVariance = variance
            threshold = level
        }
    }
    return threshold
}
