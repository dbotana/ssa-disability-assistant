package org.ssa.assistant.models.seq2seq

/**
 * The first strict maximum of [values], as transformers.js's `max()` does
 * (utils/maths.js:254-265, used by GreedySampler in generation/logits_sampler.js:124-138):
 * a tie keeps the lowest index, a NaN at index 0 wins, and a NaN later is never
 * chosen because no NaN is strictly greater than the current best.
 */
internal fun argmaxFirst(values: FloatArray): Int {
    var best = 0
    var value = values[0]
    for (i in 1 until values.size) {
        if (values[i] > value) {
            best = i
            value = values[i]
        }
    }
    return best
}
