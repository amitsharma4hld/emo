package com.amit.emopal.domain.model

/**
 * "About 500 meters", "about 1.2 kilometers" — never a falsely precise "537 meters", since every
 * distance this app has is a GPS reading or an API estimate, not a surveyed figure. Rounds to the
 * nearest 100m under a kilometre, nearest tenth of a km above.
 */
fun roundedDistance(meters: Int): String = if (meters < 1_000) {
    "${(meters / 100) * 100} meters"
} else {
    "%.1f kilometers".format(meters / 1000f)
}
