package dev.taskai.domain

/** Offline energy gate. Consecutive loud frames start speech; a longer quiet interval ends it. */
class VoiceEndpoint {
    private var floor = 85.0
    private var voiced = 0
    private var quiet = 0
    private var elapsed = 0
    var heardSpeech = false
        private set

    fun frame(rms: Double, samples: Int): Boolean {
        elapsed += samples
        val isVoice = rms >= maxOf(160.0, floor * 2.9)
        if (!isVoice && !heardSpeech) floor = floor * .9 + rms * .1
        if (isVoice) {
            voiced += samples
            quiet = 0
            if (voiced >= 4000) heardSpeech = true
        } else {
            voiced = 0
            quiet += samples
        }
        return if (heardSpeech) quiet >= 22_400 else elapsed >= 112_000
    }
}
