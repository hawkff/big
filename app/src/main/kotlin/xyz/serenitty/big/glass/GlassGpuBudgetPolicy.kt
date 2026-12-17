package xyz.serenitty.big.glass

internal class GlassGpuBudgetPolicy {
    private val overruns = BooleanArray(32)
    private var next = 0
    private var samples = 0
    private var overBudget = 0
    private var warmup = 0
    private var lastVsync = 0L
    var limited = false
        private set

    fun record(vsyncNs: Long, gpuNs: Long, budgetNs: Long): Boolean {
        if (limited) return true
        if (vsyncNs <= lastVsync || gpuNs <= 0 || budgetNs <= 0) return false
        if (lastVsync != 0L && vsyncNs - lastVsync > 1_000_000_000L) discardSamples()
        lastVsync = vsyncNs
        if (warmup < 4) {
            warmup++
            return false
        }
        if (overruns[next]) overBudget--
        overruns[next] = gpuNs > budgetNs
        if (overruns[next]) overBudget++
        next = (next + 1) % overruns.size
        if (samples < overruns.size) samples++
        limited = samples == overruns.size && overBudget >= 8
        return limited
    }

    fun discardSamples() {
        overruns.fill(false)
        next = 0
        samples = 0
        overBudget = 0
        warmup = 0
        lastVsync = 0
    }

    fun reset() {
        limited = false
        discardSamples()
    }
}
