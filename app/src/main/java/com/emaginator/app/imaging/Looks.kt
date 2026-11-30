package com.emaginator.app.imaging

import androidx.compose.runtime.Immutable

/** A colour/tone "look". Shared by the live camera preview, capture pipeline and editor. */
@Immutable
data class Look(val id: String, val name: String, val adjustments: Adjustments)

object Looks {
    val Original = Look("original", "Original", Adjustments.None)

    /** Signature rendering: accurate, gently warm colour, soft highlight roll-off, open shadows. */
    val Natural = Look(
        "natural", "Natural",
        Adjustments(natural = 1f, contrast = 0.05f, vibrance = 0.02f, clarity = 0.05f),
    )

    val Vivid = Look(
        "vivid", "Vivid",
        Adjustments(natural = 0.6f, vibrance = 0.35f, saturation = 0.08f, contrast = 0.18f, clarity = 0.15f),
    )

    val Portrait = Look(
        "portrait", "Portrait",
        Adjustments(natural = 1f, warmth = 0.08f, clarity = -0.12f, highlights = -0.2f, shadows = 0.15f, vibrance = 0.05f),
    )

    val Golden = Look(
        "golden", "Golden",
        Adjustments(natural = 0.7f, warmth = 0.28f, tint = 0.05f, fade = 0.05f, contrast = 0.10f, vibrance = 0.1f),
    )

    val Nordic = Look(
        "nordic", "Nordic",
        Adjustments(natural = 0.6f, warmth = -0.16f, saturation = -0.12f, fade = 0.10f, contrast = 0.04f, highlights = -0.1f),
    )

    val Film = Look(
        "film", "Film",
        Adjustments(natural = 0.8f, fade = 0.14f, grain = 0.28f, contrast = 0.12f, saturation = -0.08f, warmth = 0.06f, vignette = 0.2f),
    )

    // Film emulations: tone, colour, grain size and halation of classic stocks (original recipes).
    val Warm400 = Look(
        "warm400", "Warm 400",
        Adjustments(natural = 0.7f, warmth = 0.12f, tint = 0.03f, saturation = -0.12f, contrast = -0.04f, fade = 0.08f,
            highlights = -0.25f, shadows = 0.10f, grain = 0.22f, halation = 0.25f),
    )

    val Chrome64 = Look(
        "chrome64", "Chrome 64",
        Adjustments(natural = 0.4f, saturation = 0.14f, vibrance = 0.10f, contrast = 0.26f, blacks = -0.15f,
            warmth = 0.04f, grain = 0.12f, halation = 0.12f, vignette = 0.15f),
    )

    val Tungsten800 = Look(
        "tungsten800", "Tungsten 800",
        Adjustments(natural = 0.4f, warmth = -0.22f, tint = 0.05f, contrast = 0.12f, fade = 0.06f, shadows = 0.10f,
            grain = 0.30f, halation = 0.85f),
    )

    val Mono400 = Look(
        "mono400", "Mono 400",
        Adjustments(mono = 1f, monoFilter = 0.4f, contrast = 0.35f, blacks = -0.10f, clarity = 0.15f, grain = 0.45f),
    )

    val Mono = Look(
        "mono", "Mono",
        Adjustments(natural = 0.5f, mono = 1f, contrast = 0.15f, clarity = 0.1f),
    )

    /** Radiograph-style rendering. An artistic effect: a phone camera cannot see inside objects. */
    val XRay = Look(
        "xray", "X-Ray",
        Adjustments(xray = 1f, clarity = 0.65f, sharpness = 0.35f, contrast = 0.15f, vignette = 0.45f, grain = 0.10f, highlights = -0.2f),
    )

    val Noir = Look(
        "noir", "Noir",
        Adjustments(mono = 1f, monoFilter = 1f, contrast = 0.4f, blacks = -0.2f, vignette = 0.35f, grain = 0.2f, clarity = 0.2f),
    )

    val all = listOf(Original, Natural, Vivid, Portrait, Warm400, Chrome64, Tungsten800, Mono400, Golden, Nordic, Film, Mono, Noir, XRay)
    // Original (straight from the camera) first, then the colour looks, then film and black & white.
    val camera = listOf(Original, Natural, Vivid, Warm400, Chrome64, Tungsten800, Mono400, Portrait, Golden, Nordic, Film, Mono, Noir, XRay)
    val film = setOf(Warm400.id, Chrome64.id, Tungsten800.id, Mono400.id, Film.id)

    fun byId(id: String) = all.firstOrNull { it.id == id } ?: Natural
}
