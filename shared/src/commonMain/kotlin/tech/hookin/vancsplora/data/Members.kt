package tech.hookin.vancsplora.data

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.drop
import tech.hookin.vancsplora.Arrivals
import tech.hookin.vancsplora.Phone

/** Everything that only exists for members and people with an invitation. */
class Members(val saved: Saved, val phone: Phone) {
    val crew = Crew()
    val keeper = Keeper(saved, crew)
    val bell = Bell(crew, phone)
}

/** Null on the web, where nothing about accounts shows. */
val LocalMembers = staticCompositionLocalOf<Members?> { null }

/** True for someone who joined. Words about what stays on the phone depend on it. */
val isMember: Boolean @Composable get() = LocalMembers.current?.crew?.joined == true

/** Keeps the phones of a member the same while the app runs: on start, on coming to the front, and shortly after a change. */
@Composable
fun KeepInStep(members: Members) {
    val owner = LocalLifecycleOwner.current
    val (crew, keeper, bell) = Triple(members.crew, members.keeper, members.bell)
    val saved = members.saved
    LaunchedEffect(members, crew.session) {
        keeper.note()
        bell.settle()
        if (!crew.joined) return@LaunchedEffect
        // While something is being sent, further changes wait together for the next round.
        snapshotFlow { listOf(saved.trips, saved.ideas, saved.plans, saved.likes, saved.log, saved.lists, saved.wishes, saved.home) }.drop(1).conflate().collect {
            keeper.note()
            if (!keeper.due) return@collect
            delay(4.seconds)
            keeper.sync()
        }
    }
    LaunchedEffect(members, crew.session, owner) {
        if (!crew.joined) return@LaunchedEffect
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            bell.settle()
            // Looking something up in another app and coming back is not a reason to ask everything again.
            val last = keeper.last
            if (keeper.due || last == null || Clock.System.now() - last > 1.minutes) { keeper.sync(); crew.refresh() }
            var pause = 1.minutes
            while (true) {
                delay(pause)
                pause = if (!keeper.due || keeper.sync() is Reply.Yes) 1.minutes else minOf(pause * 2, 15.minutes)
            }
        }
    }
    LaunchedEffect(members) { Arrivals.address.collect { if (it != null) bell.settle() } }
}
