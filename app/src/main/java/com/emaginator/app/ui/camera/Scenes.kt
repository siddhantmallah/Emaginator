package com.emaginator.app.ui.camera

import androidx.compose.runtime.Immutable
import com.emaginator.app.imaging.Looks
import com.emaginator.app.ui.glass.Ic

/** A recognised scene and how to shoot it best. */
@Immutable
data class Scene(
    val id: String,
    val name: String,
    val icon: Int,
    val lookId: String,
    val hint: String,
    val mode: CameraMode? = null,
    val zoom: Float? = null,
)

/**
 * Turns on-device image labels + exposure stats into a scene, like a camera's scene optimiser.
 */
object Scenes {
    private fun s(id: String, name: String, icon: Int, look: String, hint: String, mode: CameraMode? = null, zoom: Float? = null) =
        Scene(id, name, icon, look, hint, mode, zoom)

    val Night = s("night", "Night", Ic.Moon, Looks.Natural.id, "Night mode merges frames for clean detail", CameraMode.Night)
    val People = s("people", "People", Ic.User, Looks.Portrait.id, "Portrait mode blurs the background", CameraMode.Portrait)
    val Food = s("food", "Food", Ic.Utensils, Looks.Vivid.id, "Rich colour · try shooting from above")
    val Flowers = s("flowers", "Flowers", Ic.Flower2, Looks.Natural.id, "Get close with Macro for petal detail", CameraMode.Macro)
    val Pets = s("pets", "Pets", Ic.PawPrint, Looks.Portrait.id, "Portrait mode, get down to their eye level", CameraMode.Portrait)
    val Sunset = s("sunset", "Sunset", Ic.Sunset, Looks.Golden.id, "Golden look keeps the warm glow")
    val Landscape = s("landscape", "Landscape", Ic.MountainSnow, Looks.Natural.id, "Go wide for more sky", zoom = 0.6f)
    val Greenery = s("greenery", "Greenery", Ic.Trees, Looks.Natural.id, "Natural colour keeps greens true")
    val Sky = s("sky", "Sky", Ic.CloudSun, Looks.Nordic.id, "Put the horizon on a third line")
    val Snow = s("snow", "Snow", Ic.Snowflake, Looks.Nordic.id, "Tap snow and nudge exposure up")
    val City = s("city", "City", Ic.Building, Looks.Chrome64.id, "Keep verticals straight with the level")
    val Vehicle = s("vehicle", "Vehicle", Ic.Car, Looks.Vivid.id, "Low angle makes it look powerful")
    val Text = s("text", "Text", Ic.FileText, Looks.Chrome64.id, "Hold parallel to the page for sharp text")
    val Indoor = s("indoor", "Indoor", Ic.Sofa, Looks.Warm400.id, "Warm film tones suit indoor light")
    val General = s("general", "Scene", Ic.Aperture, Looks.Natural.id, "Natural colour")

    private val rules: List<Pair<Scene, List<String>>> = listOf(
        Food to listOf("food", "dessert", "fruit", "vegetable", "cuisine", "baked", "pizza", "cake", "bread", "coffee", "drink", "dish", "meal", "cookie", "sushi", "salad"),
        Flowers to listOf("flower", "petal", "blossom", "rose", "sunflower", "bouquet"),
        Pets to listOf("dog", "cat", "pet", "puppy", "kitten", "bird", "horse", "animal"),
        Sunset to listOf("sunset", "sunrise", "dusk"),
        Snow to listOf("snow", "ice", "winter"),
        Landscape to listOf("mountain", "lake", "beach", "sea", "ocean", "river", "waterfall", "field", "landscape", "hill", "desert", "coast", "canyon"),
        Sky to listOf("sky", "cloud"),
        Greenery to listOf("tree", "forest", "grass", "garden", "leaf", "plant", "jungle", "park"),
        City to listOf("building", "skyscraper", "tower", "city", "bridge", "architecture", "street", "church", "monument"),
        Vehicle to listOf("car", "vehicle", "motorcycle", "bicycle", "bus", "truck", "train", "aircraft"),
        Text to listOf("text", "paper", "poster", "document", "menu", "book", "screen", "monitor", "computer", "whiteboard", "newspaper"),
        Indoor to listOf("room", "furniture", "couch", "desk", "shelf", "interior", "bed", "kitchen", "lamp", "curtain", "table", "chair"),
    )

    fun classify(labels: List<Pair<String, Float>>, stats: SceneStats, faces: Int): Scene {
        if (stats.luma < 0.12f && stats.dark > 0.5f) return Night
        if (faces > 0) return People
        val lower = labels.map { it.first.lowercase() to it.second }
        var best: Scene? = null
        var bestScore = 0f
        for ((scene, words) in rules) {
            val score = lower.filter { (l, _) -> words.any { l.contains(it) } }.sumOf { it.second.toDouble() }.toFloat()
            if (score > bestScore) { bestScore = score; best = scene }
        }
        val pick = best ?: General
        // A warm, saturated sky is a sunset even if the labeller only says "sky".
        if ((pick == Sky || pick == Landscape) && stats.warm > 0.12f && stats.saturation > 0.3f) return Sunset
        return pick
    }
}
