package org.ssa.assistant.core

import kotlin.test.Test
import org.ssa.assistant.core.engine.Engine
import org.ssa.assistant.core.json.Json
import org.ssa.assistant.core.json.asString
import org.ssa.assistant.core.schema.Schema
import org.ssa.assistant.core.schema.SchemaLoader

/**
 * The engine cases the interview navigation depends on: a changed yes/no
 * answer prunes what no longer applies and opens what now does, and the
 * Back/Skip pass can find what was skipped. Mirrors the matching blocks in
 * tests/engine-walk.js.
 */
class EngineBranchTest {

    private val schema: Schema = SchemaLoader.load()
    private val clock: () -> Double = { 1_000_000.0 }

    /** A saved session as store.js hands it back: answers only, no cursor. */
    private fun saved(vararg answers: Pair<String, Json>): Json.Obj = Json.Obj().also { state ->
        state["answers"] = Json.Obj().also { a ->
            for ((key, value) in answers) a[key] = value
        }
    }

    @Test
    fun aChangedBranchAnswerPrunesWhatNoLongerApplies() {
        val engine = Engine(schema, saved(
            "forms" to Json.Str("ds"),
            "for_self" to Json.bool(false),
            "helper_name" to Json.Str("Stale Helper"),
            "helper_phone" to Json.Str("2075550100"),
        ), clock)

        engine.setAnswer("for_self", true)
        val a = engine.answers()
        check(!a.entries.containsKey("helper_name")) { "stale helper name survived: ${a.entries}" }
        check(!a.entries.containsKey("helper_phone")) { "stale helper phone survived: ${a.entries}" }
        check((a["forms"] as? Json.Str)?.value == "ds") { "the form choice was pruned" }
    }

    @Test
    fun formGatingIsNotAReasonToPrune() {
        val engine = Engine(schema, saved(
            "forms" to Json.Str("both"),
            "for_self" to Json.bool(true),
            "first_name" to Json.Str("Ada"),
        ), clock)

        engine.setAnswer("forms", "ssa")
        check(engine.answers()["for_self"] == Json.True) {
            "answers from an un-chosen form were pruned: ${engine.answers().entries}"
        }
    }

    @Test
    fun formGatedStarterKitAnswersSurviveChoosingOneForm() {
        // A form-gated askIf is form gating too: "both" -> "ds" must keep the
        // Starter Kit's conditions and jobs.
        val engine = Engine(schema, saved(
            "forms" to Json.Str("both"),
            "for_self" to Json.bool(true),
            "conditions" to Json.Arr(mutableListOf(Json.Obj().also { it["name"] = Json.Str("Asthma") })),
            "jobs" to Json.Arr(mutableListOf(Json.Obj().also { it["employer"] = Json.Str("Acme") })),
        ), clock)

        engine.setAnswer("forms", "ds")
        val a = engine.answers()
        check(a.entries.containsKey("conditions")) { "conditions were pruned: ${a.entries}" }
        check(a.entries.containsKey("jobs")) { "jobs were pruned: ${a.entries}" }
    }

    @Test
    fun formGatedDsAnswersSurviveAddingTheStarterKit() {
        // "ds" -> "both" must keep the DS-only marital status and DS job list.
        val engine = Engine(schema, saved(
            "forms" to Json.Str("ds"),
            "for_self" to Json.bool(true),
            "marital_status" to Json.Str("married"),
            "ds_jobs" to Json.Arr(mutableListOf(Json.Obj().also { it["employer"] = Json.Str("Acme") })),
        ), clock)

        engine.setAnswer("forms", "both")
        val a = engine.answers()
        check(a.entries.containsKey("marital_status")) { "marital status was pruned: ${a.entries}" }
        check(a.entries.containsKey("ds_jobs")) { "DS jobs were pruned: ${a.entries}" }
    }

    @Test
    fun changingForSelfOpensAnEarlierGap() {
        val engine = Engine(schema, saved(
            "forms" to Json.Str("both"),
            "for_self" to Json.bool(true),
        ), clock)

        val before = engine.firstGap()
        engine.setAnswer("for_self", false)
        val after = engine.firstGap()
        check(after < before) { "the first gap did not move back: $after !< $before" }
        check(engine.jumpTo("helper_name")?.id == "helper_name") { "the helper name cannot be opened" }
    }

    @Test
    fun canBackAndSkippedTargetsFollowTheHistory() {
        val engine = Engine(schema, null, clock)
        check(!engine.canBack()) { "there is nothing to go back to at the start" }
        engine.submit("ssa")
        check(engine.canBack()) { "a submitted answer left nothing behind" }
        engine.skip()
        check(engine.skippedTargets().map { it.id } == listOf("first_name")) {
            "the skipped question was not offered: ${engine.skippedTargets().map { it.id }}"
        }
        engine.back()
        check(engine.skippedTargets().isEmpty()) {
            "back did not discard the skip: ${engine.skippedTargets().map { it.id }}"
        }
    }

    @Test
    fun backPassesOverHistoryAChangeSwitchedOff() {
        val custom = schema.copy(sections = listOf(Json.Obj().also { section ->
            section["id"] = Json.Str("s")
            section["title"] = Json.Str("S")
            section["questions"] = Json.Arr(mutableListOf(
                Json.Obj().also { q ->
                    q["id"] = Json.Str("a")
                    q["prompt"] = Json.Str("A?")
                    q["type"] = Json.Str("yesno")
                },
                Json.Obj().also { q ->
                    q["id"] = Json.Str("b")
                    q["prompt"] = Json.Str("B?")
                    q["type"] = Json.Str("text")
                    q["askIf"] = Json.Obj().also { rule ->
                        rule["eq"] = Json.Arr(mutableListOf(Json.Str("a"), Json.True))
                    }
                },
                Json.Obj().also { q ->
                    q["id"] = Json.Str("c")
                    q["prompt"] = Json.Str("C?")
                    q["type"] = Json.Str("text")
                },
            ))
        }))

        val engine = Engine(custom, null, clock)
        engine.submit(true)
        engine.submit("x")
        check(engine.current()?.id == "c") { "did not walk to c" }
        engine.setAnswer("a", false)
        check(!engine.answers().entries.containsKey("b")) { "the switched-off answer survived" }
        check(engine.back()?.id == "a") { "back landed on a switched-off question" }
    }
}
