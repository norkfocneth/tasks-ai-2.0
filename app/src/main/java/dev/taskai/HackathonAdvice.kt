package dev.taskai

import dev.taskai.domain.Deadlines
import java.time.Instant
import java.time.ZonedDateTime

fun hackathonAdvice(event: Entry, entries: List<Entry>, now: ZonedDateTime = ZonedDateTime.now()): String {
    val details = event.text.substringAfter('\n',"")
    val date = Deadlines.parse(details,"Hackathon",now)?.due?.let {
        Instant.ofEpochMilli(it).atZone(now.zone).toLocalDate()
    } ?: return "Add the event date after | to check for exam clashes."
    val exam = entries.firstOrNull {
        it.kind=="Exam" && !it.done && it.due?.let { due ->
            Instant.ofEpochMilli(due).atZone(now.zone).toLocalDate()
        } == date
    }
    return when {
        exam!=null -> "This overlaps with "+exam.text.substringBefore('\n')+". Check the timings before registering."
        details.contains("overnight",true) -> "No saved exam on the start date. Check your next morning before committing to an overnight event."
        else -> "No saved exam on the event date. If the theme fits your project, consider registering."
    }
}
