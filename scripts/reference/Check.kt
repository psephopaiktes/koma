package dev.koma.camera

// One line per chart, containing 24 linear RGB triples in reading order.
// Use the actual 8-bit output stage with a fixed identity meter on both builds.
fun main() {
    val recipe = Recipe(Look.CAMERA, Ratio.SENSOR)
    val frame = RenderFrame(Area(0, 0, 24, 24), recipe, raw = true, preview = false)
    generateSequence(::readLine).forEach { line ->
        val samples = line.split(' ').map(String::toFloat).toFloatArray()
        require(samples.size == 72 && samples.all { it.isFinite() })
        val film = Film(frame, recipe, raw = true, seed = 127, camera = CameraLight.identity)
        film.process({ _, rgb -> samples.copyInto(rgb) }) { y, row ->
            if (y == 0) println(row.joinToString(" ") { pixel ->
                "${pixel ushr 16 and 255} ${pixel ushr 8 and 255} ${pixel and 255}"
            })
        }
    }
}
