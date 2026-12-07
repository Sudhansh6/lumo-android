package com.sudhansh6.lumo

import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** The phone owns the zone. Read it on each call so automatic changes and travel take effect immediately. */
internal object LumoTime {
    private val promptFormat = DateTimeFormatter.ofPattern("EEEE d MMMM yyyy, HH:mm '('VV', UTC'xxx')'", Locale.ENGLISH)

    fun now(): ZonedDateTime = ZonedDateTime.now(ZoneId.systemDefault())
    fun format(at: ZonedDateTime = now()): String = promptFormat.format(at)
    fun format(at: Instant): String = format(at.atZone(now().zone))
}
