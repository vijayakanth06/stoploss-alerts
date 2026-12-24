package com.stoploss.core

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

object Market {
    val IST: ZoneId = ZoneId.of("Asia/Kolkata")
    val OPEN: LocalTime = LocalTime.of(9, 15)
    val CLOSE: LocalTime = LocalTime.of(15, 30)
    fun now(epoch: Long): ZonedDateTime = Instant.ofEpochSecond(epoch).atZone(IST)
    fun isTradingDay(d: LocalDate, holidays: Set<LocalDate> = emptySet()) =
        d.dayOfWeek != DayOfWeek.SATURDAY && d.dayOfWeek != DayOfWeek.SUNDAY && d !in holidays
    fun isOpen(epoch: Long, holidays: Set<LocalDate> = emptySet()): Boolean {
        val t = now(epoch)
        return isTradingDay(t.toLocalDate(), holidays) && !t.toLocalTime().isBefore(OPEN) && !t.toLocalTime().isAfter(CLOSE)
    }
    /** Epoch seconds of the next market open at or after [epoch]. */
    fun nextOpen(epoch: Long, holidays: Set<LocalDate> = emptySet()): Long {
        var d = now(epoch).toLocalDate()
        repeat(15) {
            val open = d.atTime(OPEN).atZone(IST).toEpochSecond()
            val close = d.atTime(CLOSE).atZone(IST).toEpochSecond()
            if (isTradingDay(d, holidays) && epoch <= close) return maxOf(open, epoch)
            d = d.plusDays(1)
        }
        return epoch + 86400
    }
}
