package org.avmedia.gshockapi.casio

/**
 * Whether the end of the setup of the watch `watch` (its link's key, the address) writes the time, for a connection
 * of `kind` (the `0x10` answer's byte 8; null: not known). Only the kinds without the `0x39` exchange: on 13 and 14
 * the watch asks itself (`39 02`) and is always answered. Default: always, as before. Set by the app; kept out of
 * the setup's companion so the setup holds no state reachable by name.
 */
object TimeAtSetup {
    @Volatile var decide: (watch: String, kind: Int?) -> Boolean = { _, _ -> true }
}
