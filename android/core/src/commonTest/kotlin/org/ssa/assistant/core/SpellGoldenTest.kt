package org.ssa.assistant.core

import kotlin.test.Test
import kotlin.test.assertEquals
import org.ssa.assistant.core.golden.Golden
import org.ssa.assistant.core.json.Json
import org.ssa.assistant.core.json.asArray
import org.ssa.assistant.core.json.asObject
import org.ssa.assistant.core.json.asString
import org.ssa.assistant.core.json.treeEquals
import org.ssa.assistant.core.json.writeJson

/**
 * The `spell` golden: src/spell.js over a fixed table of utterances.
 * The Kotlin parser must give the same ops, the same applied spelling, the same
 * value, and the same spoken and screen forms for every case.
 */
class SpellGoldenTest {

    private val golden = Golden.load("spell").asObject()!!

    private fun strOf(j: Json?): String? = (j as? Json.Str)?.value

    private fun show(s: String?): String = if (s == null) "null" else Json.Str(s).writeJson()

    private fun opsJson(ops: List<SpellOp>): Json = Json.Arr(ops.mapTo(mutableListOf()) { op ->
        Json.Obj().also { o ->
            o["t"] = Json.Str(op.t)
            if (op.v != null) o["v"] = Json.Str(op.v!!)
        }
    })

    @Test
    fun theLimitMatchesTheGolden() {
        assertEquals((golden["maxSpelled"] as Json.Num).value.toInt(), MAX_SPELLED)
    }

    @Test
    fun everyCaseMatchesTheGolden() {
        val cases = golden["cases"]!!.asArray()!!.items.map { it.asObject()!! }
        val wrong = mutableListOf<String>()
        for ((i, c) in cases.withIndex()) {
            val start = strOf(c["start"]) ?: ""
            val input = strOf(c["input"]) ?: ""
            val ops = parseSpelling(input)
            val gotOps = opsJson(ops)
            if (!gotOps.treeEquals(c["ops"]!!)) {
                wrong.add("cases[$i] ${c["input"]!!.writeJson().take(80)}: ops ${gotOps.writeJson()}, want ${c["ops"]!!.writeJson()}")
            }
            val spelled = applySpelling(start, ops)
            if (spelled != strOf(c["spelled"])) {
                wrong.add("cases[$i]: spelled ${show(spelled)}, want ${c["spelled"]!!.writeJson()}")
            }
            val value = spelledValue(spelled)
            if (value != strOf(c["value"])) {
                wrong.add("cases[$i]: value ${show(value)}, want ${c["value"]!!.writeJson()}")
            }
            val speech = spellLetters(spelled, "speech")
            if (speech != strOf(c["speech"])) {
                wrong.add("cases[$i]: speech ${show(speech)}, want ${c["speech"]!!.writeJson()}")
            }
            val screen = spellLetters(spelled, "screen")
            if (screen != strOf(c["screen"])) {
                wrong.add("cases[$i]: screen ${show(screen)}, want ${c["screen"]!!.writeJson()}")
            }
        }
        assertEquals(emptyList<String>(), wrong.take(10), "${wrong.size} case(s) differ from the JS reference")
    }
}
