package com.sudhansh6.lumo

import java.math.BigDecimal
import java.math.MathContext
import java.util.Locale

/** Unit constants, not an intent classifier. Base = value × scale (SI, litres, seconds or bytes). */
internal object AnswerUnits {
    data class Unit(val id: String, val dimension: String, val scale: BigDecimal)
    private val mc = MathContext.DECIMAL128
    private val aliases = linkedMapOf<String, Unit>()
    private fun unit(id: String, dimension: String, scale: String, vararg names: String) {
        val unit = Unit(id, dimension, scale.toBigDecimal())
        (names.toList() + id).forEach { aliases[it.lowercase(Locale.ROOT)] = unit }
    }
    init {
        unit("mm", "length", "0.001", "millimeter", "millimeters", "millimetre", "millimetres")
        unit("cm", "length", "0.01", "centimeter", "centimeters", "centimetre", "centimetres")
        unit("m", "length", "1", "meter", "meters", "metre", "metres")
        unit("km", "length", "1000", "kilometer", "kilometers", "kilometre", "kilometres")
        unit("in", "length", "0.0254", "inch", "inches")
        unit("ft", "length", "0.3048", "foot", "feet")
        unit("yd", "length", "0.9144", "yard", "yards")
        unit("mi", "length", "1609.344", "mile", "miles")
        unit("mg", "mass", "0.001", "milligram", "milligrams")
        unit("g", "mass", "1", "gram", "grams")
        unit("kg", "mass", "1000", "kilogram", "kilograms", "kilo", "kilos")
        unit("oz", "mass", "28.349523125", "ounce", "ounces")
        unit("lb", "mass", "453.59237", "lbs", "pound", "pounds")
        unit("ml", "volume", "0.001", "milliliter", "milliliters", "millilitre", "millilitres")
        unit("l", "volume", "1", "liter", "liters", "litre", "litres")
        unit("US gal", "volume", "3.785411784", "gallon", "gallons", "gal")
        unit("US cup", "volume", "0.2365882365", "cup", "cups")
        unit("s", "duration", "1", "sec", "secs", "second", "seconds")
        unit("min", "duration", "60", "mins", "minute", "minutes")
        unit("h", "duration", "3600", "hr", "hrs", "hour", "hours")
        unit("day", "duration", "86400", "days")
        unit("week", "duration", "604800", "weeks")
        unit("m/s", "speed", "1")
        unit("km/h", "speed", "0.2777777777777777777777777777777778", "kph", "kmh")
        unit("mph", "speed", "0.44704")
        unit("m²", "area", "1", "m2", "sq m")
        unit("ft²", "area", "0.09290304", "ft2", "sq ft")
        unit("ha", "area", "10000", "hectare", "hectares")
        unit("acre", "area", "4046.8564224", "acres")
        unit("B", "data", "1", "byte", "bytes")
        unit("KB", "data", "1000", "kilobyte", "kilobytes")
        unit("MB", "data", "1000000", "megabyte", "megabytes")
        unit("GB", "data", "1000000000", "gigabyte", "gigabytes")
        unit("KiB", "data", "1024")
        unit("MiB", "data", "1048576")
        unit("GiB", "data", "1073741824")
        // Temperature is evaluated as exact rational math in convert, not a rounded Fahrenheit factor.
        unit("°C", "temperature", "1", "c", "celsius", "°c")
        unit("°F", "temperature", "1", "f", "fahrenheit", "°f")
        unit("K", "temperature", "1", "kelvin")
    }

    fun find(text: String): Unit? = aliases[text.trim().lowercase(Locale.ROOT)]
    fun convert(amount: BigDecimal, from: Unit, to: Unit): BigDecimal? {
        if (from.dimension != to.dimension) return null
        if (from == to) return amount
        if (from.dimension == "temperature") {
            val celsius = when (from.id) {
                "°F" -> amount.subtract(BigDecimal(32)).multiply(BigDecimal(5)).divide(BigDecimal(9), mc)
                "K" -> amount.subtract("273.15".toBigDecimal())
                else -> amount
            }
            return when (to.id) {
                "°F" -> celsius.multiply(BigDecimal(9)).divide(BigDecimal(5), mc).add(BigDecimal(32))
                "K" -> celsius.add("273.15".toBigDecimal())
                else -> celsius
            }
        }
        return amount.multiply(from.scale, mc).divide(to.scale, mc)
    }
}
