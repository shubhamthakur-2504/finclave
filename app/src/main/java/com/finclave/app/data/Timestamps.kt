package com.finclave.app.data

import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.YearMonth
import java.time.ZoneId

/** Conversions between stored epoch millis and the calendar the user sees (the phone's time zone). */
object Timestamps {

    private val zone: ZoneId get() = ZoneId.systemDefault()

    fun of(date: LocalDate, time: LocalTime): Long = LocalDateTime.of(date, time).atZone(zone).toInstant().toEpochMilli()

    /**
     * A statement row usually has a date but no time. Such rows are placed at the start of
     * their day, one second apart, so they keep the order the statement listed them in.
     */
    fun ofStatementRow(date: LocalDate, time: LocalTime?, positionInDay: Int): Long =
        of(date, time ?: LocalTime.MIDNIGHT.plusSeconds(positionInDay.toLong().coerceAtMost(86_399)))

    fun dateTime(epochMillis: Long): LocalDateTime = Instant.ofEpochMilli(epochMillis).atZone(zone).toLocalDateTime()

    fun dateOf(epochMillis: Long): LocalDate = dateTime(epochMillis).toLocalDate()

    fun monthOf(epochMillis: Long): YearMonth = YearMonth.from(dateOf(epochMillis))

    fun startOf(month: YearMonth): Long = month.atDay(1).atStartOfDay(zone).toInstant().toEpochMilli()
}
