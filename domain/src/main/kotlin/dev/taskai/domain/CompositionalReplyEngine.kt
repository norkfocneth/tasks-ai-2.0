package dev.taskai.domain

import java.time.ZonedDateTime
import java.util.Locale

/**
 * Dynamic compositional human reply builder + slang mirroring engine.
 * Combines Openers x Empathy/Personal Bridges x Core Answers x Closing Hooks so replies
 * feel alive and varied across thousands of turns instead of static templates.
 */
object CompositionalReplyEngine {
    private val slangTokens = listOf("bro", "bhai", "yaar", "dude", "dost")

    fun detectUserSlang(rawQuery: String, preferredSlang: String? = null): String {
        val norm = HinglishNormalizer.normalize(rawQuery)
        val found = slangTokens.firstOrNull { Regex("""\b${Regex.escape(it)}\b""").containsMatchIn(norm) }
        return found ?: preferredSlang?.takeIf { it.isNotBlank() } ?: "yaar"
    }

    private val hiOpenersCasual = listOf(
        "Haan{name_or_slang}", "Arre{name_or_slang}", "Suno{name_or_slang}",
        "Bilkul{name_or_slang}", "Acha{name_or_slang}", "Dekho{name_or_slang}",
        "Batao{name_or_slang}", "Chalo{name_or_slang}", "Mast{name_or_slang}",
        "Sahi hai{name_or_slang}", "Ready hoon{name_or_slang}", "Yahi hoon{name_or_slang}",
        "Cool{name_or_slang}", "Badhiya{name_or_slang}", "Haanji{name_or_slang}",
    )

    private val enOpenersCasual = listOf(
        "Hey{name_suffix}", "Gotcha{name_suffix}", "Alright{name_suffix}",
        "Fair enough{name_suffix}", "Makes sense{name_suffix}", "Right on{name_suffix}",
        "Sure thing{name_suffix}", "Hear you{name_suffix}", "Okay{name_suffix}",
        "Good call{name_suffix}", "Totally{name_suffix}", "Here with you{name_suffix}",
    )

    private val hiOpenersSupportive = listOf(
        "Ek second ruko{name_or_slang}", "Samajh sakta hoon{name_or_slang}",
        "Dil chhota mat karo{name_or_slang}", "Easy lo abhi{name_or_slang}",
        "Tension na lo{name_or_slang}", "Main saath hoon{name_or_slang}",
    )

    private val enOpenersSupportive = listOf(
        "Take a slow breath first{name_suffix}", "I hear you{name_suffix}",
        "Totally understandable{name_suffix}", "Go easy on yourself right now{name_suffix}",
        "Step back for a second{name_suffix}", "I've got your back{name_suffix}",
    )

    private val hiClosingHooks = listOf(
        "Aaj sabse pehle kya niptana chahoge?",
        "Chaho toh iske liye quick timer ya reminder laga doon?",
        "Koi aur cheez mind mein chal rahi ho toh seedha bolo.",
        "Ek chhota step chunte hain — kaunsa subject/kaam uthayein?",
        "Bas 10-15 min start karoge toh flow khud ban jayega.",
        "Batao, abhi break chahiye ya ek chhota sprint maarein?",
        "Agar koi deadline ya tension ho toh share karo, milkar sort karte hain.",
        "Main yahin hoon — bolte raho ya voice mode use kar lo!",
    )

    private val enClosingHooks = listOf(
        "What's the main thing you want to tackle next?",
        "Want me to set a short timer or reminder for that?",
        "Pick one small 10-minute step — what feels easiest right now?",
        "Tell me whatever else is on your plate and we'll sort it out.",
        "Take a quick breather if you need one, or let's jump right in.",
        "We can break this down one step at a time whenever you're ready.",
    )

    /**
     * Builds a fresh non-repeating conversational reply for open-ended queries when
     * no structured command, dialogue card, or Tier-2 generative LLM response overrides it.
     */
    fun composeOpenFallback(
        query: String,
        hinglish: Boolean,
        mood: String,
        userName: String?,
        dialogue: DialogueState,
        chronotype: String,
        peakHourLabel: String,
        goal: String?,
        now: ZonedDateTime,
        recentTopics: List<String>,
        doneToday: Int,
        preferredSlang: String? = null,
    ): Pair<String, String?> {
        val slang = detectUserSlang(query, preferredSlang)
        val nameOrSlang = when {
            userName != null -> ", $userName"
            hinglish -> " $slang"
            else -> ""
        }
        val nameSuffix = userName?.let { ", $it" }.orEmpty()

        val supportive = mood in setOf("TIRED_LOW", "STRESSED_ANXIOUS", "FRUSTRATED_STUCK")
        val openerRaw = if (hinglish) {
            dialogue.pickVariant("cmp_open_hi_${if (supportive) "s" else "c"}", if (supportive) hiOpenersSupportive else hiOpenersCasual)
        } else {
            dialogue.pickVariant("cmp_open_en_${if (supportive) "s" else "c"}", if (supportive) enOpenersSupportive else enOpenersCasual)
        }
        val opener = openerRaw
            .replace("{name_or_slang}", nameOrSlang)
            .replace("{name_suffix}", nameSuffix)

        val bridge = buildMoodAndContextBridge(
            hinglish = hinglish,
            mood = mood,
            chronotype = chronotype,
            peakHourLabel = peakHourLabel,
            goal = goal,
            now = now,
            recentTopics = recentTopics,
            doneToday = doneToday,
            dialogue = dialogue,
        )

        val (closing, expectedQIntent) = if (query.trim().endsWith("?")) {
            if (hinglish) {
                dialogue.pickVariant("cmp_q_hi", listOf(
                    "Iske baare mein thoda aur detail bataoge toh exact plan bana dunga.",
                    "Agar yeh study ya schedule se juda hai toh subject/time batao, turant sort karte hain!",
                )) to "ASK_TOPIC"
            } else {
                dialogue.pickVariant("cmp_q_en", listOf(
                    "Give me a little more context on that and I'll map out concrete next steps.",
                    "If this ties into your classes or deadlines, tell me which one so we can plan it cleanly.",
                )) to "ASK_TOPIC"
            }
        } else {
            val hook = if (hinglish) {
                dialogue.pickVariant("cmp_close_hi", hiClosingHooks)
            } else {
                dialogue.pickVariant("cmp_close_en", enClosingHooks)
            }
            val intentTag = if (hook.contains("niptana") || hook.contains("tackle") || hook.contains("subject")) {
                "ASK_TOP_TASK"
            } else null
            hook to intentTag
        }

        val full = "$opener — $bridge $closing".replace(Regex(""" {2,}"""), " ").trim()
        return full to expectedQIntent
    }

    /** Wraps an AI question follow-up cleanly when the user directly answers AI's previous question. */
    fun respondToFollowUpAnswer(
        answer: String,
        questionIntent: String,
        hinglish: Boolean,
        userName: String?,
        dialogue: DialogueState,
    ): String? {
        val clean = answer.trim()
        if (clean.length !in 2..90 || clean.endsWith("?")) return null
        val nameSuffix = userName?.let { ", $it" }.orEmpty()
        return when (questionIntent) {
            "ASK_TOP_TASK" -> {
                dialogue.observeTopic(clean)
                dialogue.offerAction(DialogueState.Offer("Spoken reminder", "Task: ${clean.take(48)}", 25))
                if (hinglish) {
                    "Perfect$nameSuffix! Toh abhi **$clean** ko #1 priority banate hain. Chaho toh iske liye check-in reminder laga doon?"
                } else {
                    "Locked in$nameSuffix—let's make **$clean** priority #1 right now. Want me to set a short check-in reminder?"
                }
            }
            "CHECKIN_OUTCOME" -> {
                val good = Regex("""(?i)\b(?:good|great|awesome|mast|badhiya|accha|acha|solid|done|khatam|cleared|passed)\b""").containsMatchIn(clean)
                val tough = Regex("""(?i)\b(?:bad|tough|hard|mushkil|bekar|average|theek tha|thik tha|so-so)\b""").containsMatchIn(clean)
                when {
                    good -> if (hinglish) "Kya baat hai$nameSuffix!! Mehnat rang laayi — ab thoda relax aur treat banta hai!" else "Awesome news$nameSuffix!! Take a breather and enjoy that win."
                    tough -> if (hinglish) "Koi baat nahi$nameSuffix, jo ho gaya woh peeche chhodo — next wale pe dhyan dete hain aur fresh restart karte hain." else "Shake it off$nameSuffix—focus shifts to what's next, and we'll adjust the plan."
                    else -> if (hinglish) "Samajh gaya$nameSuffix — experience se hi sharpness aati hai. Agla focus kya rakhna hai?" else "Got it$nameSuffix—every run builds momentum. What do you want to tackle next?"
                }
            }
            else -> null
        }
    }

    private fun buildMoodAndContextBridge(
        hinglish: Boolean,
        mood: String,
        chronotype: String,
        peakHourLabel: String,
        goal: String?,
        now: ZonedDateTime,
        recentTopics: List<String>,
        doneToday: Int,
        dialogue: DialogueState,
    ): String {
        val lateHour = now.hour >= 23 || now.hour <= 3
        val topicHint = recentTopics.lastOrNull()?.takeIf { it.isNotBlank() }

        return when (mood) {
            "STRESSED_ANXIOUS" -> if (hinglish) {
                dialogue.pickVariant("cmp_b_stress_hi", listOf(
                    "ek saath sab sochne se hi weight lagta hai, par ek-ek chhote block mein har cheez doable hoti hai.",
                    topicHint?.let { "$it ko bhi hum chhote-chhote pieces mein easily cover kar sakte hain." }
                        ?: "abhi poora mountain nahi, bas ek chhota manageable step set karte hain.",
                ))
            } else {
                dialogue.pickVariant("cmp_b_stress_en", listOf(
                    "everything looks huge when viewed all at once, so shrinking it to a single 20-minute block helps fast.",
                    "let's take the pressure down first and pick just one clear next step.",
                ))
            }
            "TIRED_LOW" -> if (hinglish) {
                dialogue.pickVariant("cmp_b_tired_hi", listOf(
                    if (lateHour) "raat kaafi ho chuki hai aur body rest maang rahi hogi — aaj light rakhte hain."
                    else "low energy mein zabardasti kheenchne se better hai 15-20 min paani + power break le lena.",
                    if (doneToday > 0) "aaj tumne already $doneToday kaam nipta diye hain, thoda pace slow karna completely valid hai."
                    else "aaj gentle pace rakho, khud par extra pressure mat dalo.",
                ))
            } else {
                dialogue.pickVariant("cmp_b_tired_en", listOf(
                    "running on empty lowers retention anyway—water plus a short recharge beats forcing it.",
                    if (lateHour) "it's pretty late already, so keeping things light is smart." else "a gentler pace today is completely fine.",
                ))
            }
            "FRUSTRATED_STUCK" -> if (hinglish) {
                dialogue.pickVariant("cmp_b_frust_hi", listOf(
                    "jab koi cheez baar-baar atak jaaye toh frustration bilkul natural hai — 5 min screen se door hatkar fresh dekhne se solution jaldi click hota hai.",
                    "bina panic ke assumption break down karte hain — thoda pause leke ek clean angle se try karein?",
                ))
            } else {
                dialogue.pickVariant("cmp_b_frust_en", listOf(
                    "hitting a wall is super frustrating—a 5-minute reset away from the screen usually unlocks the missing piece.",
                    "stepping back from the noise for two minutes often makes the fix obvious.",
                ))
            }
            "HAPPY_WIN" -> if (hinglish) {
                dialogue.pickVariant("cmp_b_happy_hi", listOf(
                    "yeh vibe aur momentum zabardast lag raha hai aaj!",
                    goal?.let { "isi consistency se tum apne goal ($it) ke aur kareeb pahunch rahe ho!" }
                        ?: "aaj ka flow kaafi mast chal raha hai, is win ko count karo!",
                ))
            } else {
                dialogue.pickVariant("cmp_b_happy_en", listOf(
                    "love that momentum today!",
                    "that energy compounds quickly—definitely count this win!",
                ))
            }
            else -> if (hinglish) {
                dialogue.pickVariant("cmp_b_neut_hi", listOfNotNull(
                    "aaj sab badhiya lag raha hai — bolo kis baare mein baat karein ya kya sort karna hai?",
                    topicHint?.let { "hum abhi $it par baat kar rahe the — usi pe aage badhein ya kuch aur?" },
                    goal?.let { "yaad hai tumhara goal ($it) — batao aaj kis taraf step lena hai?" },
                    "batao aaj chill mood hai, random baatein karni hain, ya kisi kaam pe focus maarein?",
                ))
            } else {
                dialogue.pickVariant("cmp_b_neut_en", listOfNotNull(
                    "things are smooth on my end — what's happening in your day right now?",
                    topicHint?.let { "we were just talking about $it — want to pick up there or switch gears?" },
                    "tell me whether you want to chat casually, brainstorm, or knock out a quick task.",
                ))
            }
        }
    }
}
