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
    /** NSE equity holidays on weekdays, from NSE's published list for 2026 and 2027. Add each new year's list here. */
    val HOLIDAYS: Set<LocalDate> = listOf(
        "2026-12-25",
        "2027-01-26", "2027-03-10", "2027-03-22", "2027-03-26", "2027-04-14", "2027-04-15",
        "2027-04-19", "2027-05-17", "2027-06-16", "2027-10-29",
    ).map(LocalDate::parse).toSet()
    fun now(epoch: Long): ZonedDateTime = Instant.ofEpochSecond(epoch).atZone(IST)
    fun isTradingDay(d: LocalDate, holidays: Set<LocalDate> = HOLIDAYS) =
        d.dayOfWeek != DayOfWeek.SATURDAY && d.dayOfWeek != DayOfWeek.SUNDAY && d !in holidays
    fun isOpen(epoch: Long, holidays: Set<LocalDate> = HOLIDAYS): Boolean {
        val t = now(epoch)
        return isTradingDay(t.toLocalDate(), holidays) && !t.toLocalTime().isBefore(OPEN) && !t.toLocalTime().isAfter(CLOSE)
    }
    /** The trading day [n] trading days after [d]. */
    fun addTradingDays(d: LocalDate, n: Int, holidays: Set<LocalDate> = HOLIDAYS): LocalDate {
        var x = d; var left = n
        while (left > 0) { x = x.plusDays(1); if (isTradingDay(x, holidays)) left-- }
        return x
    }
    /** True in the few minutes after 3:30 PM on a trading day, when the day's last candle can be judged. */
    fun justClosed(epoch: Long, holidays: Set<LocalDate> = HOLIDAYS): Boolean {
        val t = now(epoch)
        val close = t.toLocalDate().atTime(CLOSE).atZone(IST).toEpochSecond()
        return isTradingDay(t.toLocalDate(), holidays) && epoch > close && epoch <= close + 6 * 60
    }
    /** Epoch seconds of the next market open at or after [epoch]. */
    fun nextOpen(epoch: Long, holidays: Set<LocalDate> = HOLIDAYS): Long {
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

/**
 * Smart checking: look every 5 minutes while every stock is well above its stop, and every 20 seconds
 * once any stock is within 2% of it. Nothing runs outside market hours or with nothing to watch.
 */
object Schedule {
    const val SLOW = 5 * 60L
    const val FAST = 20L
    const val NEAR = 2.0

    /** [fast]: keep checking every 20 s. Otherwise wake once at [nextAt] (null: nothing to wake for). */
    data class Decision(val fast: Boolean, val nextAt: Long?)

    /** [gaps]: for each stock still being watched, how far its price is above its stop in %, or null if no price yet. */
    fun decide(now: Long, gaps: List<Double?>, holidays: Set<java.time.LocalDate> = Market.HOLIDAYS): Decision {
        if (gaps.isEmpty()) return Decision(false, null)
        val window = Market.isOpen(now, holidays) || Market.justClosed(now, holidays)
        if (!window) return Decision(false, Market.nextOpen(now, holidays))
        if (gaps.any { it != null && it < NEAR }) return Decision(true, null)
        return Decision(false, now + SLOW)
    }

    /** Next time at [hour]:[minute] IST after [now]; [tradingOnly] skips weekends and holidays. */
    fun nextAt(now: Long, hour: Int, minute: Int, tradingOnly: Boolean, holidays: Set<java.time.LocalDate> = Market.HOLIDAYS): Long {
        var d = Market.now(now).toLocalDate()
        repeat(20) {
            val t = d.atTime(hour, minute).atZone(Market.IST).toEpochSecond()
            if (t > now && (!tradingOnly || Market.isTradingDay(d, holidays))) return t
            d = d.plusDays(1)
        }
        return now + 86400
    }
}
