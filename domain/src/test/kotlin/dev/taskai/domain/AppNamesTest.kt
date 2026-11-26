package dev.taskai.domain

import java.time.ZonedDateTime
import org.junit.Assert.*
import org.junit.Test

class AppNamesTest {
    @Test fun spacesPunctuationScriptAndCase() {
        for(q in listOf("chat GPT","CHAT  g p t","Chat-GPT","Chat.GPT","चैट जीपीटी","ＣｈａｔＧＰＴ")) {
            assertEquals(q,0,AppNames.rank("ChatGPT","com.openai.chatgpt",q))
        }
    }
    @Test fun commandsKeepAppLabels() {
        for(q in listOf("open Chat GPT","please launch Chat GPT","Chat GPT ko open karo","Chat GPT kholo","Chat GPT खोलो")) {
            assertEquals(Plan("App","Chat GPT"),Planner.parse(q,ZonedDateTime.now()))
        }
    }
    @Test fun partialMatchesAreNeverExact() {
        assertEquals(1,AppNames.rank("ChatGPT companion","app.other","chat gpt"))
        assertEquals(99,AppNames.rank("Maps","maps","Chat GPT"))
        assertEquals(99,AppNames.rank("Maps","maps","..."))
        assertNull(AppNames.requestedApp("can Chat GPT help me?"))
    }
}
