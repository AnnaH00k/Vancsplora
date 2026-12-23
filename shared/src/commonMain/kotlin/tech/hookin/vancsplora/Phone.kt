package tech.hookin.vancsplora

import kotlinx.coroutines.flow.MutableStateFlow
import tech.hookin.vancsplora.data.Compass
import tech.hookin.vancsplora.model.InviteCode
import tech.hookin.vancsplora.model.Platform
import tech.hookin.vancsplora.model.PushOpen

/** What only the phone itself can do for members. The web has none, and nothing there asks for one. */
interface Phone {
    val platform: Platform
    /** The model, such as "Pixel 9", to tell one's devices apart. Not the name someone gave it. */
    val device: String
    /**
     * The code of the family this build was made for, or null. With it the tour can ask who someone is. It comes from the
     * settings of the build and is never part of the project.
     */
    val family: String? get() = null
    /** Where the phone is. The same one for as long as the app runs. */
    val compass: Compass

    /** False when this build of the app was made without the keys for notifications. Then nobody is asked about them. */
    val canNotify: Boolean
    /** Whether the phone's own settings let notifications through. */
    suspend fun allowsNotifications(): Boolean
    /** The system's question. It answers for itself when someone has answered before. */
    suspend fun askForNotifications(): Boolean
    /** Asks Apple or Google for this phone's address. It arrives through [Arrivals.address], now and whenever it changes. */
    fun listen()
    /** Gives the address up again. */
    fun stopListening()
    fun openNotificationSettings()

    fun copy(text: String)
    fun share(text: String)
    /** Lets someone choose where [text] is kept as a file called [name]. */
    fun save(name: String, text: String)
}

/** Where someone wants to go who came from outside the app. */
sealed interface Errand {
    /** From an invitation. It only fills in the code: joining takes a tap of its own. */
    data class Join(val code: String) : Errand
    data object Wishes : Errand
    data object Requests : Errand
    data object Crew : Errand
}

/** What reaches the app from outside, perhaps before there is a screen to show it on. */
object Arrivals {
    /** This phone's push address. */
    val address = MutableStateFlow<String?>(null)
    val errand = MutableStateFlow<Errand?>(null)

    fun pushAddress(value: String) { address.value = value }

    /** Someone opened [url] with this app. Anything but an invitation is left alone. */
    fun link(url: String) {
        if (!url.startsWith(AppConfig.JOIN_LINK, ignoreCase = true)) return
        errand.value = Errand.Join(InviteCode.read(url).orEmpty())
    }

    /** Someone tapped a notification. [open] is its field of that name. */
    fun notification(open: String?) {
        errand.value = when (open) {
            PushOpen.WISHES -> Errand.Wishes
            PushOpen.REQUESTS -> Errand.Requests
            PushOpen.CREW -> Errand.Crew
            else -> return
        }
    }
}
