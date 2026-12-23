package com.flash.headway.app

import com.flash.headway.engine.Leg

import com.flash.headway.engine.MINUTE
import com.flash.headway.engine.RouteDeparture
import com.flash.headway.engine.Schedule
import com.flash.headway.engine.asDeparture
import com.flash.headway.engine.lineDirKey
import com.flash.headway.engine.routeGroup
import com.flash.headway.engine.IST
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import com.flash.headway.data.DayType
import com.flash.headway.engine.serviceDate

/** The next departures on a saved route, plus what's needed for last-train and closed states. */
data class RouteStatus(
    val route: SavedRoute,
    val now: Long,
    /** Upcoming departures, the first one being the next train. May run into tomorrow. */
    val departures: List<RouteDeparture>,
    val last: RouteDeparture?,
    /** The next train is on the next service day. */
    val closed: Boolean,
    /** Trains still run tonight from this station, just none left on this route. */
    val running: Boolean,
    val late: Boolean,
    val remainingToday: Int,
    /** Set when this is planned for another time instead of now (quick look only). */
    val plan: PlanTime? = null,
    /** The option shown first: the next train, or for "arrive by", the latest one that makes it. */
    val best: Int = 0,
    /** A quick look, not a saved route (it may be the same stations as one). */
    val isPreview: Boolean = false,
    /** The trip with changes the rider is following on this route, train by train. */
    val trip: RouteDeparture? = null,
    /** If the followed trip's next train is missed: the next way on from where it's boarded. */
    val tripBackup: RouteDeparture? = null,
) {
    val next: RouteDeparture? get() = departures.firstOrNull()

    /** Index of the first departure that belongs to tomorrow, or -1. */
    val tomorrowFrom: Int get() = if (closed) 0 else departures.indexOfFirst { it.trip.serviceDate != departures.first().trip.serviceDate }

    /** When this card next changes: the shown train leaves, or a followed trip's next train or arrival. */
    val nextChange: Long?
        get() {
            if (plan != null) return null
            val t = trip ?: return next?.dep
            val leg = t.legs?.firstOrNull { it.dep > now }
            // A train on its way arriving ends the chance to say it was missed.
            return listOfNotNull(next?.dep, leg?.dep ?: t.arr, t.ridingLeg(now)?.arr).minOrNull()
        }
}

/**
 * Departures on [route] with the rider's static delay applied: trains that run [delayMin] late
 * leave that much after their timetabled time, so look that far back for the ones still to come.
 */
fun Schedule.delayedDepartures(route: SavedRoute, nowMs: Long, limit: Int, delayMin: Int): List<RouteDeparture> =
    delayedDepartures(route, nowMs, limit, DelayRule(delayMin))

/**
 * Departures with each train's own delay, or the route's: a late train leaves after its
 * timetabled time, so look back as far as a delay can go and keep the ones still to come.
 */
fun Schedule.delayedDepartures(route: SavedRoute, nowMs: Long, limit: Int, rule: DelayRule): List<RouteDeparture> {
    // Every route is a journey: the planner's earliest way there for each departure, a direct
    // train or one with changes, whichever arrives first.
    val raw = journeys(route.from, route.to, nowMs - DELAY_MAX * MINUTE, limit + 6).map { it.asDeparture() }
    return raw.map { it.delayed(rule) }.filter { it.dep >= nowMs }.sortedBy { it.dep }.take(limit)
}

/**
 * How late a route's trains run: [route] minutes for all of them, except trains with their own
 * delay in [byTime], keyed by the timetabled departure from the boarding station:
 * "08:14/2026-11-12" just that day, "08:14/WEEKDAY" (or SATURDAY, SUNDAY) that kind of day, and
 * "08:14" every day. The most specific one that fits wins.
 */
data class DelayRule(val route: Int = 0, val byTime: Map<String, Int> = emptyMap()) {
    /** The train's own delay and its key, if it has one. */
    fun own(timetabled: Long, dayType: DayType?): Pair<String, Int>? {
        for (key in trainKeys(timetabled, dayType)) byTime[key]?.let { return key to it }
        return null
    }

    fun forDeparture(timetabled: Long, dayType: DayType? = null): Int = own(timetabled, dayType)?.second ?: route

    /**
     * The timetabled time of a departure shown at [shown] under this rule. Trains with their own
     * delay are checked first (a shown 8:15 is the 8:13 with its own +2 before it's an 8:15 that
     * follows the route); otherwise it's the route's delay.
     */
    fun timetabledOf(shown: Long, dayType: DayType? = null): Long {
        for (d in byTime.values.toSet()) {
            val t = shown - d * MINUTE
            if (own(t, dayType)?.second == d) return t
        }
        return shown - route * MINUTE
    }
}

/** The keys a train's own delay may be under, most specific first. */
fun trainKeys(timetabled: Long, dayType: DayType?): List<String> {
    val time = timeKey(timetabled)
    return listOfNotNull("$time/${serviceDate(timetabled)}", dayType?.let { "$time/${it.name}" }, time)
}

/** "08:14": a departure as a daily key, in IST. */
fun timeKey(ms: Long): String = Instant.ofEpochMilli(ms).atZone(IST).let { "%02d:%02d".format(it.hour, it.minute) }

private val directCache = ConcurrentHashMap<String, Boolean>()

/** Whether a train runs straight from the route's start to its end, so it needs no change. */
fun isDirect(route: SavedRoute): Boolean = directCache.getOrPut(route.id) { routeGroup(route.from, route.to) != null }

/**
 * Moved by the train's own delay or the route's, remembering the timetabled time. The first
 * train's line delay is already in [dep] (the engine applied it), so the timetabled time is
 * taken back from it and [RouteDeparture.delay] counts both.
 *
 * A trip with changes gets no delay of its own: each of its trains already runs on its line's
 * delay, and the route's or a train's delay (one fixed shift for the whole trip) would be wrong.
 */
private fun RouteDeparture.delayed(rule: DelayRule): RouteDeparture {
    val line = trip.lineDelay
    val timetabled = dep - line * MINUTE
    val mins = if ((legs?.size ?: 1) > 1) 0 else rule.forDeparture(timetabled, trip.dayType)
    val off = mins * MINUTE
    return copy(
        dep = dep + off,
        arr = arr + off,
        legs = legs?.map { it.copy(dep = it.dep + off, arr = it.arr + off) },
        timetabled = timetabled,
        delay = mins + line,
    )
}

fun routeStatus(s: Schedule, route: SavedRoute, now: Long, lastWarn: Boolean, count: Int, delayMin: Int = 0): RouteStatus =
    routeStatus(s, route, now, lastWarn, count, DelayRule(delayMin))

fun routeStatus(s: Schedule, route: SavedRoute, now: Long, lastWarn: Boolean, count: Int, rule: DelayRule): RouteStatus {
    val today = s.today(now).date
    val deps = s.delayedDepartures(route, now, count, rule)
    val next = deps.firstOrNull()
    val since = now - DELAY_MAX * MINUTE
    val last = s.lastJourney(route.from, route.to, since)?.asDeparture()?.delayed(rule)
    val closed = next != null && next.trip.serviceDate != today
    return RouteStatus(
        route = route,
        now = now,
        departures = deps,
        last = last,
        closed = closed,
        running = s.departures(route.from, now, 1).any { it.trip.serviceDate == today },
        late = !closed && next != null && last != null && lastWarn && last.dep - now < 60 * MINUTE,
        remainingToday = deps.count { it.trip.serviceDate == today },
    )
}

/**
 * The trip being followed, planned again on the current delays: on its first train (found by
 * its timetabled time plus its line's delay now), the earliest way on from there. The first
 * train is kept even when the planner wouldn't pick it: it's the one the rider is on.
 */
fun Schedule.followTrip(route: SavedRoute, trip: ActiveTrip, lineDelays: Map<String, Int>): RouteDeparture? {
    val from = trip.from ?: route.from
    val at = trip.timetabled + (lineDelays[trip.firstKey] ?: 0) * MINUTE
    return (planOnTrain(from, route.to, at, trip.firstKey) ?: plan(from, route.to, at))?.asDeparture()
}

/**
 * Every train that has left [station] (the route's start by default) by [now] and can still get
 * the rider to [route]'s end, newest first: any line or direction, even one the planner wouldn't
 * pick (a train to a change station when the direct one was missed). Each comes with the way on
 * from it; picking one follows it from there.
 */
fun Schedule.tripsOnTheWay(route: SavedRoute, now: Long, station: String = route.from, lookBack: Long = 90 * MINUTE): List<RouteDeparture> =
    departures(station, now - lookBack, 400)
        .filter { it.at <= now }
        .mapNotNull { d -> planOnTrain(station, route.to, d.at, d.trip.lineDirKey) }
        .filter { it.arr > now }
        .map { it.asDeparture() }
        .sortedByDescending { it.dep }

/**
 * The next [count] trains from [station] that get to [route]'s end, whatever the line: unlike
 * the planner's list, a train with a change is kept beside a direct one that arrives as early.
 * Left out: trains that head back through [station], and ones a later train beats clearly.
 */
fun Schedule.trainsFrom(route: SavedRoute, station: String, after: Long, count: Int = 8): List<RouteDeparture> {
    val all = departures(station, after, 60)
        .distinctBy { it.trip }
        .mapNotNull { d -> planOnTrain(station, route.to, d.at, d.trip.lineDirKey) }
        .filter { j -> j.legs.drop(1).none { l -> l.stops.any { it.station == station } } }
        .map { it.asDeparture() }
    return all.filter { d -> all.none { it.dep > d.dep && it.arr + 5 * MINUTE < d.arr } }.take(count)
}

/**
 * The [ActiveTrip] that follows departure [d] on [route]: its first train, by its timetabled
 * time. [from] is where it starts when that isn't the route's start (joining partway).
 */
fun followOf(route: SavedRoute, d: RouteDeparture, from: String? = null): ActiveTrip? {
    val first = d.legs?.firstOrNull() ?: return null
    return ActiveTrip(route.id, first.trip.lineDirKey, d.timetabled ?: (d.dep - first.trip.lineDelay * MINUTE), from?.takeIf { it != route.from })
}

/** The rest of [route] joined partway: the first way on from [station] to its end, leaving at or after [at]. */
fun Schedule.tripFrom(route: SavedRoute, station: String, at: Long): RouteDeparture? =
    plan(station, route.to, at)?.asDeparture()

/**
 * The way on if the train of followed trip [trip] that has just left was missed: the earliest
 * from where it was to be boarded, from now. A train is only known to be missed once it's gone,
 * so this is offered while it's on its way (left, not yet arrived); null otherwise.
 */
fun Schedule.backupFor(route: SavedRoute, trip: RouteDeparture, now: Long): RouteDeparture? {
    val leg = trip.ridingLeg(now) ?: return null
    return plan(leg.from, route.to, maxOf(now, leg.dep + MINUTE))?.asDeparture()
}

/** The followed trip's train on its way at [now] (left, not yet arrived), if any. */
fun RouteDeparture.ridingLeg(now: Long): Leg? = legs.orEmpty().lastOrNull { it.dep <= now && now < it.arr }

/** Where a followed trip is at [now]: the next train to board (by index), or past the last one. */
fun RouteDeparture.nextLeg(now: Long): Int = legs.orEmpty().indexOfFirst { it.dep > now }

enum class PlanMode { LEAVE, ARRIVE }

/** Plan a quick look for another time: leave at, or arrive by, [at]. */
data class PlanTime(val mode: PlanMode, val at: Long)

/**
 * Trains for a chosen time instead of now. "Leave at": the first ones from then. "Arrive by":
 * the latest ones that still get there in time, found by probing the trip's length and looking
 * back from the deadline. Works for direct trains and trips with changes alike.
 */
fun planStatus(s: Schedule, route: SavedRoute, plan: PlanTime, count: Int, rule: DelayRule = DelayRule()): RouteStatus {
    val deps = when (plan.mode) {
        PlanMode.LEAVE -> s.delayedDepartures(route, plan.at, count, rule)
        PlanMode.ARRIVE -> {
            val probe = s.delayedDepartures(route, plan.at - 180 * MINUTE, 1, rule).firstOrNull()
            if (probe == null) {
                emptyList()
            } else {
                val start = plan.at - (probe.arr - probe.dep) - 45 * MINUTE
                s.delayedDepartures(route, start, 40, rule).filter { it.arr <= plan.at }.takeLast(count)
            }
        }
    }
    return RouteStatus(
        route = route,
        now = plan.at,
        departures = deps,
        last = null,
        closed = false,
        running = true,
        late = false,
        remainingToday = deps.size,
        plan = plan,
        best = if (plan.mode == PlanMode.ARRIVE) (deps.size - 1).coerceAtLeast(0) else 0,
    )
}

