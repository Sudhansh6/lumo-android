package com.sudhansh6.lumo

import android.content.Context
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The airport lexicon: `assets/entities/airports.tsv` (IATA, city, name, country, lat, lng), the large and medium
 * airports with scheduled service from OurAirports (public domain). The airport editor searches it and lists nearby
 * airports; entity recognition reads the same table.
 */
internal object Airports {
    data class Airport(val code: String, val city: String, val name: String, val country: String, val lat: Double, val lng: Double)

    @Volatile private var loaded: List<Airport>? = null

    fun all(context: Context): List<Airport> = loaded ?: context.assets.open("entities/airports.tsv").bufferedReader()
        .useLines { lines -> lines.mapNotNull(::parse).toList() }.also { loaded = it }

    fun parse(line: String): Airport? {
        val f = line.split('\t')
        if (f.size < 6) return null
        return Airport(f[0], f[1], f[2], f[3], f[4].toDoubleOrNull() ?: return null, f[5].toDoubleOrNull() ?: return null)
    }

    /** Code first, then city, then name matches. */
    fun search(all: List<Airport>, query: String, limit: Int = 6): List<Airport> {
        val q = query.trim()
        return all.asSequence().mapNotNull { a ->
            when {
                a.code.equals(q, true) -> 0
                a.code.startsWith(q, true) -> 1
                a.city.startsWith(q, true) -> 2
                a.name.contains(q, true) || a.city.contains(q, true) -> 3
                else -> null
            }?.let { rank -> rank to a }
        }.sortedBy { it.first }.take(limit).map { it.second }.toList()
    }

    /** The airports within [km] of [code], nearest first, with their distance in whole km. */
    fun near(all: List<Airport>, code: String, limit: Int = 5, km: Int = 250): List<Pair<Airport, Int>> {
        val from = all.firstOrNull { it.code.equals(code, true) } ?: return emptyList()
        return all.asSequence().filter { it !== from }.map { it to distance(from, it) }
            .filter { it.second <= km }.sortedBy { it.second }.take(limit).toList()
    }

    private fun distance(a: Airport, b: Airport): Int {
        fun rad(d: Double) = Math.toRadians(d)
        val h = sin(rad(b.lat - a.lat) / 2).pow(2) + cos(rad(a.lat)) * cos(rad(b.lat)) * sin(rad(b.lng - a.lng) / 2).pow(2)
        return (2 * 6371 * asin(sqrt(h))).roundToInt()
    }
}
