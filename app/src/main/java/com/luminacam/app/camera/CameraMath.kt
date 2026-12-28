package com.luminacam.app.camera

import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Raw channel gains (red, green, blue) that neutralise a light source of [kelvin].
 * Uses Tanner Helland's blackbody fit; gains are normalised so none drops below 1.0,
 * which the Camera2 HAL would otherwise clamp.
 */
fun kelvinToGains(kelvin: Int): FloatArray {
    val t = kelvin / 100.0
    val red = if (t <= 66) 255.0 else 329.698727446 * (t - 60).pow(-0.1332047592)
    val green = if (t <= 66) 99.4708025861 * ln(t) - 161.1195681661 else 288.1221695283 * (t - 60).pow(-0.0755148492)
    val blue = when {
        t >= 66 -> 255.0
        t <= 19 -> 1.0
        else -> 138.5177312231 * ln(t - 10) - 305.0447927307
    }
    val r = (green / red.coerceIn(1.0, 255.0)).toFloat()
    val b = (green / blue.coerceIn(20.0, 255.0)).toFloat()
    val floor = minOf(r, 1f, b)
    return floatArrayOf(r / floor, 1f / floor, b / floor)
}

fun shutterLabel(ns: Long): String {
    val seconds = ns / 1e9
    return if (seconds >= 1) "${seconds.roundToInt()}s" else "1/${(1 / seconds).roundToInt()}"
}
