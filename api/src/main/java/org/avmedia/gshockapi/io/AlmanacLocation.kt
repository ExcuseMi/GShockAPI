package org.avmedia.gshockapi.io

/**
 * Set by the app: the place for the sunrise and sunset of the watch named so, asked at each time sync of a watch that
 * takes it ([org.avmedia.gshockapi.driver.Keys.ALMANAC_LOCATION]); null (or an answer of null) writes nothing.
 */
object AlmanacLocation {
    @Volatile var provider: ((watchName: String) -> Pair<Double, Double>?)? = null
}
