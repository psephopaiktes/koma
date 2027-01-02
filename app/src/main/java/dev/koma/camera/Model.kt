package dev.koma.camera

import java.io.File

enum class Look { CAMERA, SNAP }
enum class Flash { OFF, AUTO, ON }
enum class Ratio(val long: Int, val short: Int) {
    SQUARE(1,1), PRINT(5,4), SENSOR(4,3), FILM(3,2), WIDE(16,9);

    fun label(horizontal: Boolean) = if (horizontal) "$long:$short" else "$short:$long"
    fun aspect(horizontal: Boolean) = if (horizontal) long.toFloat()/short else short.toFloat()/long
}

/** Metering from the still capture result. Missing fields are unknown, not requested settings. */
data class ShotLight(
    val aperture: Double?,
    val seconds: Double?,
    val iso: Int?,
    val fired: Boolean?,
    val compensation: Float?
)

data class Recipe(
    val look: Look,
    val ratio: Ratio,
    val keepRaw: Boolean = false, // Archive the source after save. Never selects capture inputs.
    // Extra crop relative to the full source. Snap uses a 3:2 base BEFORE ratio crop.
    val crop: Float = 1f,
    val ev: Float = 0f, // Requested AE offset, fallback if the result omits compensation
    val imported: Boolean = false,
    val editEv: Float = 0f,
    val light: ShotLight? = null
)

// Keep the button label independent of the unrounded 3:2 field used for Snap.
data class Lens(val id: String, val mm: Int, val snapBaseMm: Float = mm.toFloat())
data class CameraState(
    val lenses: List<Lens> = emptyList(),
    val lens: Lens? = null,
    val ready: Boolean = false,
    val raw: Boolean = false,
    val flash: Boolean = false,
    val evMin: Float = 0f,
    val evMax: Float = 0f,
    val maxZoom: Float = 4f,
    val locked: Boolean = false,
    val faceX: Float? = null,
    val faceY: Float? = null,
    val dark: Boolean = false,
    val error: String? = null
)

data class Source(val jpeg: File?, val dng: File?)
// Independent of the APK that might export this photo later.
internal const val RENDERER_REVISION = 11

data class Development(
    val usedRaw: Boolean, val warning: String? = null, val light: ShotLight? = null
)
