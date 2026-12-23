package com.flash.headway

import com.flash.headway.app.ActiveTrip
import com.flash.headway.app.SavedRoute
import com.flash.headway.app.decodeTrip
import com.flash.headway.app.delayedDepartures
import com.flash.headway.app.encodeTrip
import com.flash.headway.app.followTrip
import com.flash.headway.app.followOf
import com.flash.headway.app.tripsOnTheWay
import com.flash.headway.app.tripFrom
import com.flash.headway.app.trainsFrom
import com.flash.headway.app.backupFor
import com.flash.headway.app.nextLeg
import com.flash.headway.engine.IST
import com.flash.headway.engine.MINUTE
import com.flash.headway.engine.Schedule
import com.flash.headway.engine.lineDirKey
import java.time.LocalDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FollowTripTest {
    private fun at(h: Int, mi: Int): Long = LocalDateTime.of(2026, 10, 12, h, mi).atZone(IST).toInstant().toEpochMilli()

    private val route = SavedRoute("guindy", "koyambedu")

    private fun firstTrip() = Schedule().delayedDepartures(route, at(8, 10), 3, 0).first { (it.legs?.size ?: 1) > 1 }

    @Test
    fun aFollowedTripIsTheSameTripAfterItsFirstTrainLeaves() {
        val d = firstTrip()
        val trip = ActiveTrip(route.id, d.legs!!.first().trip.lineDirKey, d.timetabled!!)
        val followed = Schedule().followTrip(route, trip, emptyMap())!!
        assertEquals(d.legs!!.map { it.dep to it.arr }, followed.legs!!.map { it.dep to it.arr })
    }

    @Test
    fun aFollowedTripKeepsItsFirstTrainWhenThatLineRunsLate() {
        val d = firstTrip()
        val key = d.legs!!.first().trip.lineDirKey
        val trip = ActiveTrip(route.id, key, d.timetabled!!)
        val lines = mapOf(key to 3)
        val followed = Schedule(lineDelays = lines).followTrip(route, trip, lines)!!
        assertEquals(d.dep + 3 * MINUTE, followed.dep)
        assertTrue(followed.arr >= d.arr)
    }

    @Test
    fun nextLegMovesOnAsEachTrainLeaves() {
        val d = firstTrip()
        val legs = d.legs!!
        assertEquals(0, d.nextLeg(legs[0].dep - MINUTE))
        assertEquals(1, d.nextLeg(legs[0].dep + 1))
        assertEquals(-1, d.nextLeg(legs.last().dep + 1))
    }

    @Test
    fun aTripAlreadyUnderWayCanBeFollowedFromTheMiddle() {
        val d = firstTrip()
        // Just after its first train has left: it's on the way, and following it finds the same trip.
        val now = d.legs!!.first().dep + MINUTE
        val onTheWay = Schedule().tripsOnTheWay(route, now)
        assertTrue(onTheWay.isNotEmpty())
        assertTrue(onTheWay.all { it.dep <= now && it.arr > now && it.legs!!.isNotEmpty() })
        assertEquals(onTheWay.sortedByDescending { it.dep }, onTheWay)
        val mine = onTheWay.first { it.dep == d.dep }
        val followed = Schedule().followTrip(route, followOf(route, mine)!!, emptyMap())!!
        assertEquals(d.legs!!.map { it.dep to it.arr }, followed.legs!!.map { it.dep to it.arr })
        assertEquals(1, followed.nextLeg(now))
    }

    @Test
    fun aTrainThePlannerWouldNotPickIsKeptOnceOnIt() {
        val d = firstTrip()
        val planned = d.legs!!.first()
        val s = Schedule()
        // The rider got on another train from the start instead: one in the other direction.
        val other = s.departures(route.from, planned.dep - 10 * MINUTE, 80)
            .first { it.trip.lineDirKey != planned.trip.lineDirKey && s.planOnTrain(route.from, route.to, it.at, it.trip.lineDirKey) != null }
        val now = other.at + MINUTE
        val onIt = s.tripsOnTheWay(route, now).first { it.legs!!.first().trip === other.trip }
        val followed = s.followTrip(route, followOf(route, onIt)!!, emptyMap())!!
        // Following it stays on that train, then plans the way on from it.
        assertEquals(other.trip.lineDirKey, followed.legs!!.first().trip.lineDirKey)
        assertEquals(other.at, followed.dep)
        assertEquals(route.to, followed.legs!!.last().to)
    }

    @Test
    fun aTripJoinedPartwayIsFollowedFromThatStation() {
        // A bus to Alandur, then the rest by metro.
        val joinAt = "alandur"
        val now = at(8, 10)
        val d = Schedule().tripFrom(route, joinAt, now)!!
        assertEquals(joinAt, d.legs!!.first().from)
        assertTrue(d.dep >= now)
        val trip = followOf(route, d, joinAt)!!
        assertEquals(joinAt, trip.from)
        val followed = Schedule().followTrip(route, trip, emptyMap())!!
        assertEquals(d.legs!!.map { it.dep to it.arr }, followed.legs!!.map { it.dep to it.arr })
        // Joining at the route's own start is just following it.
        assertNull(followOf(route, firstTrip(), route.from)!!.from)
    }

    @Test
    fun aMissedTrainHasABackupFromWhereItWasToBeBoarded() {
        val d = firstTrip()
        val legs = d.legs!!
        // Before the first train leaves there's nothing known to be missed yet.
        assertNull(Schedule().backupFor(route, d, legs[0].dep - MINUTE))
        // It has just left without the rider: the backup leaves its station after it.
        val now = legs[0].dep + MINUTE
        val first = Schedule().backupFor(route, d, now)!!
        assertEquals(legs[0].from, first.legs!!.first().from)
        assertTrue(first.dep >= now)
        assertTrue(first.arr >= d.arr)
        // The train at the change has left too: the backup leaves the change station later.
        val atChange = legs[1].dep + MINUTE
        val backup = Schedule().backupFor(route, d, atChange)!!
        assertEquals(legs[1].from, backup.legs!!.first().from)
        assertTrue(backup.dep > legs[1].dep)
        assertTrue(backup.arr >= d.arr)
        // Switching to it follows it from there.
        val moved = followOf(route, backup, backup.legs!!.first().from)!!
        assertEquals(legs[1].from, moved.from)
        val followed = Schedule().followTrip(route, moved, emptyMap())!!
        assertEquals(backup.dep, followed.dep)
        // Once the last train has arrived there's nothing left to miss.
        assertNull(Schedule().backupFor(route, d, legs.last().arr + 1))
    }

    @Test
    fun aTripRoundTripsAsText() {
        val t = ActiveTrip("guindy>koyambedu", "BLUE:REV", 1_731_900_000_000L)
        assertEquals(t, decodeTrip(encodeTrip(t)))
        assertNull(decodeTrip(null))
        assertNull(decodeTrip("a>b|BLUE:FWD"))
        assertNull(decodeTrip("a>b|BLUE:FWD|soon"))
        val joined = t.copy(from = "alandur")
        assertEquals(joined, decodeTrip(encodeTrip(joined)))
        assertNull(decodeTrip("a>b|BLUE:FWD|1731900000000|nowhere"))
    }

    /** From a change station, a train with one more change is offered beside the direct ones. */
    @Test
    fun otherTrainsIncludeOnesWithAChange() {
        val r = SavedRoute("poonamallee-bypass", "airport")
        val opts = Schedule().trainsFrom(r, "vadapalani", at(9, 26))
        val lines = opts.map { it.legs!!.first().trip.lineDirKey.substringBefore(':') }.toSet()
        assertTrue("$lines", lines.containsAll(setOf("GREEN", "INTER")))
        assertEquals(opts.sortedBy { it.dep }, opts)
        // Never a train the wrong way that only comes back through the same station.
        assertTrue(opts.none { o -> o.legs!!.drop(1).any { l -> l.stops.any { it.station == "vadapalani" } } })
        // Whatever is picked, following it stays on that train.
        opts.forEach { o -> assertEquals(o.dep, Schedule().followTrip(r, followOf(r, o, "vadapalani")!!, emptyMap())!!.dep) }
    }
}
