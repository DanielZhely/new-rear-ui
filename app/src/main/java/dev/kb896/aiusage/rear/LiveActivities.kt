package dev.kb896.aiusage.rear

import kotlin.math.abs

/**
 * LIVE ACTIVITIES ON THE BACK (the owner, 2026-11-11): the notifications that are about
 * something going on right now — a ride on its way, a turn coming up, a delivery, a flight, a
 * download — as cards on a panel of their own, a swipe from the right edge of the back's pages
 * away, "kinda like what HyperIsland does". One card a page, up and down as the back's own
 * pages go. In always-on their apps stand as icons round the top camera, as ordinary
 * notifications' do round the bottom one (AodBadges).
 *
 * What a card can say is what the app put in its notification: a title, a line or two, a
 * progress, a timer, a picture (a turn's arrow). Pure: what counts as one, and how the panel
 * slides. NotificationRelay finds them, RearDialView draws them.
 */
object LiveActivities {

    /**
     * One activity, as its notification has it now. [progress] 0 to 1, or under 0 for none
     * ([indeterminate]: a progress with no amount). [timerBase] is the wall-clock ms its timer
     * counts from, or to ([countDown]); 0 for none. [picture] is a file's path, or empty.
     */
    data class Live(
        val key: String, val pkg: String, val app: String, val title: String, val text: String,
        val progress: Float = -1f, val indeterminate: Boolean = false,
        val timerBase: Long = 0L, val countDown: Boolean = false, val picture: String = "",
        /**
         * The progress in stretches of its own, each a length and a colour (0: none of its own) —
         * Android 16's ProgressStyle, as Maps colours a route by its traffic. Empty: one plain bar.
         */
        val segLengths: List<Int> = emptyList(), val segColors: List<Int> = emptyList(),
        /** The picture that rides the progress's head (Maps' arrow), a file's path, or empty. */
        val tracker: String = "",
        /** The notification's own colour, or 0 for none: the card's ground then takes the app icon's. */
        val color: Int = 0,
        /**
         * The notification's own buttons, as it words them, and which of its actions each is
         * (the owner, 2026-11-15: "we can also have the actions at the bottom"). No more than
         * [MAX_ACTIONS], and none that asks for words to be typed.
         */
        val actions: List<String> = emptyList(), val actionIds: List<Int> = emptyList(),
        /**
         * ONE BUTTON OR TWO ARE A SLIDER, NOT BUTTONS (the owner, 2026-11-16). Two: the knob in
         * the middle and an action at either end — the one at the left ([slideLeft]) and at the
         * right ([slideRight]). One: the knob at the left as the lock's is, carried all the way
         * across for it ([slideRight]; [slideLeft] below 0). Both below 0: plain buttons (three).
         * See [slide].
         */
        val slideLeft: Int = -1, val slideRight: Int = -1,
        /**
         * The colour each end's word shows in through the knob, where it is not the card's own
         * (0): a call's — answering green, declining and hanging up red (the owner, 2026-11-16).
         */
        val slideLeftTint: Int = 0, val slideRightTint: Int = 0,
        /**
         * Whose icon stands on the card, where it is not the notification's own app's: a call's
         * comes from a part of the phone app that has no icon of its own to show (HyperOS's
         * in-call screen), so the phone app's stands for it. Empty: [pkg]'s.
         */
        val iconPkg: String = "",
        /**
         * A PICTURE SHARED TO THE BACK (SharedPhotos): its file. The card is then the picture,
         * right of the cameras, and nothing written on it. [showNow]: just shared — the back goes
         * to it.
         */
        val photo: String = "", val showNow: Boolean = false,
        /** Words shared to the back: the card is [text], large, under a "Pinned" heading. */
        val pinned: Boolean = false,
        /** An alarm ringing. */
        val alarm: Boolean = false,
        /** An alarm ringing or a call coming in, out of a pocket: the back is lit and goes to its card. */
        val urgent: Boolean = false,
        /** The back was dark when it came. */
        val wasDark: Boolean = false,
        /**
         * A button beside the slider, at the card's far right, an icon and no word: a call's
         * speaker (the owner, 2026-11-16). Which action it is, or below 0 for none; and whether
         * what it switches is on now.
         */
        val sideAction: Int = -1, val sideOn: Boolean = false,
        /** What the button beside the slider shows: [SIDE_SPEAKER], or [SIDE_CLOSE] — a cross (a ringing call's quiet). */
        val sideKind: Int = SIDE_SPEAKER,
        /** Plain buttons over the slider: what a call offers besides declining and answering ("Dismiss"). */
        val topActions: List<String> = emptyList(), val topActionIds: List<Int> = emptyList(),
    ) {
        val slides: Boolean get() = slideRight >= 0
        /** One action: from the left end all the way to the right. */
        val oneWay: Boolean get() = slides && slideLeft < 0
    }

    /** "Snooze", as the clocks word it in the languages the app is in. */
    private val SNOOZE = Regex("snooze|amân|aman|отлож|повтор|稍后|稍後|贪睡|貪睡|再响|再響|स्नूज़|स्नूज", RegexOption.IGNORE_CASE)

    /**
     * Which button is at which end of a card's slider. One: at the right, nothing at the left
     * (-1). Two: as the notification orders them, first at the left — but an [alarm]'s putting
     * off is at the left and its stopping at the right, by what they are called where one says
     * snooze, else as HyperOS's clock orders them (stop first). Null for none, or three.
     * @return their places in [titles]: the left end's, the right end's.
     */
    fun slide(titles: List<String>, alarm: Boolean): Pair<Int, Int>? = when (titles.size) {
        1 -> -1 to 0
        2 -> when (titles.indexOfFirst { SNOOZE.containsMatchIn(it) }) {
            0 -> 0 to 1
            1 -> 1 to 0
            else -> if (alarm) 1 to 0 else 0 to 1
        }
        else -> null
    }

    /** "Speaker", as the phone apps word it in the languages the app is in. */
    private val SPEAKER = Regex("speaker|difuzor|динамик|громк|扬声器|揚聲器|免提|免持|स्पीकर", RegexOption.IGNORE_CASE)

    /**
     * A CALL'S CARD, from its notification's own buttons ([titles], in its order; [typed]: asks
     * for words). Android's call notification puts declining or hanging up first and answering
     * last, whatever a phone app adds between (HyperOS: Decline, Dismiss, Answer, Answer — and
     * Hang Up, Hang up, Speaker once it is answered).
     * [incoming]: the knob in the middle, the first at the left and the last at the right.
     * Under way: the first across the whole slider, and the speaker's — by its name, or the
     * last of them on [xiaomi]'s own phone app — beside it.
     */
    class CallButtons(val left: Int, val right: Int, val side: Int, val over: List<Int> = emptyList())

    /**
     * A ringing call's own button over its slider, in place of the phone app's: [SILENCE] is not
     * one of the notification's actions (HyperOS's "Dismiss" there hangs the call up) — the
     * relay stops the ring itself and leaves the call coming in.
     */
    const val SILENCE = -2
    const val SIDE_SPEAKER = 0
    const val SIDE_CLOSE = 1

    /** Whether a button's name says "speaker": HyperOS's says "Earpiece" instead while the speaker is on. */
    fun saysSpeaker(title: String) = SPEAKER.containsMatchIn(title)

    fun callButtons(titles: List<String>, typed: List<Boolean>, incoming: Boolean, xiaomi: Boolean): CallButtons? {
        val usable = titles.indices.filter { titles[it].isNotBlank() && !typed.getOrElse(it) { false } }
        if (usable.isEmpty()) return null
        if (incoming) {
            if (usable.size < 2) return null
            // What stands between declining and answering, each once, and not either of them again
            // (HyperOS has Answer twice): buttons over the slider.
            fun said(i: Int) = titles[i].trim().lowercase()
            val ends = setOf(said(usable.first()), said(usable.last()))
            val over = usable.drop(1).dropLast(1).filter { said(it) !in ends }.distinctBy { said(it) }.take(2)
            return CallButtons(usable.first(), usable.last(), -1, over)
        }
        val speaker = usable.drop(1).lastOrNull { SPEAKER.containsMatchIn(titles[it]) }
            ?: usable.last().takeIf { xiaomi && usable.size >= 2 && titles[it].trim().lowercase() != titles[usable.first()].trim().lowercase() }
        return CallButtons(-1, usable.first(), speaker ?: -1)
    }

    /** How far along its way to an end the knob must be let go to count, 0..1. */
    const val SLIDE_COMMIT = 0.86f

    /**
     * Where a slider's knob is let go, [at] from -1 (the left end) to 1 (the right): -1 for the
     * left end's action, 1 for the right's, 0 for neither. [oneWay]'s knob rests at the left end
     * and has the whole track to cross.
     */
    fun slideEnd(at: Float, oneWay: Boolean): Int = when {
        oneWay -> if ((at + 1f) / 2f >= SLIDE_COMMIT) 1 else 0
        at >= SLIDE_COMMIT -> 1
        at <= -SLIDE_COMMIT -> -1
        else -> 0
    }

    /** No more buttons on a card than this: what a notification itself shows. */
    const val MAX_ACTIONS = 3

    /**
     * Which of a notification's actions are a card's buttons: those with a name and nothing to
     * type ([typed]: it has a reply's field), the first [MAX_ACTIONS]. Their places in the
     * notification's own list.
     */
    fun buttons(titles: List<String>, typed: List<Boolean>): List<Int> =
        titles.indices.filter { titles[it].isNotBlank() && !typed.getOrElse(it) { false } }.take(MAX_ACTIONS)

    /** No more cards than this: the newest. */
    const val MAX = 8

    /** Categories that are about something under way, whatever else the notification carries. */
    private val LIVE_CATEGORIES = setOf("navigation", "progress", "call", "stopwatch", "workout", "location_sharing")

    /**
     * Whether a notification is a live activity: one the system itself promotes as live
     * ([promoted], Android 16's), or an ONGOING one that shows a progress, runs a timer, or is of
     * a category about something under way — never what is playing ([media]: it has its own
     * page), never our own, and never one with nothing to say.
     */
    fun isLive(
        ongoing: Boolean, category: String?, hasProgress: Boolean, timer: Boolean,
        media: Boolean, own: Boolean, promoted: Boolean, hasWords: Boolean,
    ): Boolean {
        if (own || media || !hasWords) return false
        if (promoted) return true
        return ongoing && (hasProgress || timer || category in LIVE_CATEGORIES)
    }

    /**
     * Whether [pkg] is this app ([self]) — or its other build, the released one beside the one
     * in development: both installed, each showed the other's notification as a live activity.
     */
    fun ours(pkg: String, self: String) = pkg.removeSuffix(".dev") == self.removeSuffix(".dev")

    /** [activities] with [next] in: in the place of the one with its key, else first. No more than [MAX]. */
    fun with(activities: List<Live>, next: Live): List<Live> {
        val i = activities.indexOfFirst { it.key == next.key }
        return if (i >= 0) activities.toMutableList().also { it[i] = next } else (listOf(next) + activities).take(MAX)
    }

    /** A timer's figures at [nowMs]: m:ss, or h:mm:ss past the hour. */
    fun timer(base: Long, countDown: Boolean, nowMs: Long): String {
        val s = (if (countDown) base - nowMs else nowMs - base).coerceAtLeast(0L) / 1000L
        val h = s / 3600; val m = s % 3600 / 60; val sec = s % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
    }
}

/**
 * The live activities' panel sliding in from the right over the back's pages, and out again: 0
 * shut, 1 all the way in. A finger drags it by as much as it moves across the panel ([width]);
 * let go, it goes in or out by which way it was flicked, else by which is nearer. Pure, as
 * SheetMotion: times are uptime ms.
 */
class SideSlide(private val width: Float) {
    private var from = 0f
    private var to = 0f
    private var startMs = 0L
    private var lengthMs = 0L
    private var held = false
    private var base = 0f
    private var downX = 0f
    private var dx = 0f
    private val speed = FingerSpeed()

    /** In, or on its way in. */
    val heading: Boolean get() = to > 0.5f

    /** Moving by itself: [at] moves it on. */
    var settling = false
        private set

    val dragging: Boolean get() = held

    fun position(nowMs: Long): Float = when {
        held -> (base - dx / width).coerceIn(0f, 1f)
        settling -> {
            val t = if (lengthMs <= 0L) 1f else ((nowMs - startMs) / lengthMs.toFloat()).coerceIn(0f, 1f)
            from + (to - from) * (1f - (1f - t) * (1f - t))
        }
        else -> to
    }

    /** [position], and a settle that has arrived comes to rest. */
    fun at(nowMs: Long): Float {
        val p = position(nowMs)
        if (settling && nowMs - startMs >= lengthMs) settling = false
        return p
    }

    /** A finger that landed at [x] drags it from where it stands. */
    fun grab(x: Float, atMs: Long) {
        base = position(atMs)
        settling = false
        held = true
        downX = x
        dx = 0f
        speed.start(x, atMs)
    }

    fun drag(x: Float, atMs: Long): Float {
        if (!held) return position(atMs)
        speed.move(x, atMs)
        dx = x - downX
        return position(atMs)
    }

    /** Let go: in or out. A finger moving left brings it in. */
    fun release(x: Float, atMs: Long) {
        if (!held) return
        dx = x - downX
        val p = position(atMs)
        val v = speed.at(atMs)
        held = false
        val target = when {
            v < -ControlCenter.FLING -> 1f
            v > ControlCenter.FLING -> 0f
            else -> if (p >= 0.5f) 1f else 0f
        }
        go(target, atMs, p, abs(v))
    }

    /** In or out from where it stands, by itself. */
    fun show(on: Boolean, nowMs: Long) = go(if (on) 1f else 0f, nowMs, position(nowMs), 0f)

    /** Shut, now. */
    fun reset() { held = false; settling = false; from = 0f; to = 0f }

    private fun go(target: Float, nowMs: Long, p: Float, speedPx: Float) {
        from = p; to = target
        if (abs(target - p) < 0.001f) { settling = false; return }
        // Its own pace, not the control centre's: that one's floor and speed cap made every
        // flick here take the longest settle there is (the owner, 2026-11-15: "pretty slow").
        // As the pages' (PanelPager): a harder flick lands sooner, a whole width never under
        // FLUNG_MIN_MS, and a release with no speed takes its share of SETTLE_MS.
        val way = abs(target - p)
        val longest = maxOf(MIN_MS, SETTLE_MS * way)
        lengthMs = (if (speedPx <= 0f) longest
        else (FLUNG * way * width / speedPx).coerceIn(maxOf(MIN_MS, FLUNG_MIN_MS * way), longest)).toLong()
        startMs = nowMs
        settling = true
    }

    private companion object {
        const val SETTLE_MS = 380f
        const val MIN_MS = 90f
        const val FLUNG = 1.2f
        const val FLUNG_MIN_MS = 150f
    }
}
