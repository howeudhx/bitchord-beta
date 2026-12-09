package com.music.bitchord.data.settings

/** CPU budget for Automix's background analysis, not its audible mix algorithm. */
enum class AutomixPerformanceMode(val inferenceThreads: Int) {
    EFFICIENT(1),
    BALANCED(2),
    PERFORMANCE(4),
    ;

    /**
     * Whether analysis yields to playback rather than competing with it.
     *
     * Every mode but [PERFORMANCE] does: a pass is tens of seconds of decoding
     * and inference for a mix the listener hears later, and the track playing
     * now must not wait behind it. The thread count is what the modes still
     * differ in, and what to raise when analysis is wanted sooner than that.
     */
    val yieldsToPlayback: Boolean get() = this != PERFORMANCE
}
