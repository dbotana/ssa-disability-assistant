package org.ssa.assistant.models.nllb

import org.ssa.assistant.core.json.Json
import org.ssa.assistant.core.json.JsonParser
import org.ssa.assistant.core.json.asBoolean
import org.ssa.assistant.core.json.asDouble

/**
 * The model and generation facts the NLLB runner needs. Only greedy decoding
 * with ForcedBOS (and optional ForcedEOS) is supported; unsupported generation
 * settings are rejected when the config is loaded.
 */
data class NllbConfig(
    val dModel: Int,
    val encoderLayers: Int,
    val decoderLayers: Int,
    val encoderHeads: Int,
    val decoderHeads: Int,
    val vocabSize: Int,
    val maxPositionEmbeddings: Int,
    val decoderStartTokenId: Int,
    val eosTokenId: Int,
    val padTokenId: Int,
    val maxLength: Int,
    val forcedEosTokenId: Int?,
) {
    companion object {
        fun fromJson(configJson: String, generationConfigJson: String): NllbConfig {
            val model = JsonParser.parse(configJson).asObj("config")
            val generation = JsonParser.parse(generationConfigJson).asObj("generation_config")

            val decoderStart = generation.intOrNull("decoder_start_token_id")
                ?: model.int("decoder_start_token_id")
            val eos = generation.intOrNull("eos_token_id") ?: model.int("eos_token_id")
            val pad = generation.intOrNull("pad_token_id") ?: model.int("pad_token_id")
            val maxLength = generation.intOrNull("max_length") ?: model.int("max_length")
            val forcedEos = generation.intOrNull("forced_eos_token_id")
                ?: model.intOrNull("forced_eos_token_id")

            require((generation.intOrNull("num_beams") ?: 1) <= 1) {
                "num_beams must be 1 in generation_config.json"
            }
            require((generation.boolOrNull("do_sample") ?: false) == false) {
                "do_sample must be false in generation_config.json"
            }
            require((generation.doubleOrNull("repetition_penalty") ?: 1.0) == 1.0) {
                "repetition_penalty must be 1 in generation_config.json"
            }
            require((generation.intOrNull("no_repeat_ngram_size") ?: 0) <= 0) {
                "no_repeat_ngram_size must be 0 in generation_config.json"
            }
            require((generation.intOrNull("min_length") ?: 0) <= 0) {
                "min_length must be 0 in generation_config.json"
            }
            require((generation.intOrNull("min_new_tokens") ?: 0) <= 0) {
                "min_new_tokens must be 0 in generation_config.json"
            }
            require(generation.nonNull("bad_words_ids") == null) {
                "bad_words_ids must be null in generation_config.json"
            }
            require(generation.nonNull("begin_suppress_tokens") == null) {
                "begin_suppress_tokens must be null in generation_config.json"
            }

            return NllbConfig(
                dModel = model.int("d_model"),
                encoderLayers = model.int("encoder_layers"),
                decoderLayers = model.int("decoder_layers"),
                encoderHeads = model.int("encoder_attention_heads"),
                decoderHeads = model.int("decoder_attention_heads"),
                vocabSize = model.int("vocab_size"),
                maxPositionEmbeddings = model.int("max_position_embeddings"),
                decoderStartTokenId = decoderStart,
                eosTokenId = eos,
                padTokenId = pad,
                maxLength = maxLength,
                forcedEosTokenId = forcedEos,
            )
        }

        private fun Json.asObj(what: String): Json.Obj =
            this as? Json.Obj ?: throw IllegalArgumentException("$what must be a JSON object")

        private fun Json.Obj.double(key: String): Double =
            this[key]?.asDouble() ?: throw IllegalArgumentException("$key is missing or not a number")

        private fun Json.Obj.int(key: String): Int = double(key).toInt()

        private fun Json.Obj.doubleOrNull(key: String): Double? = this[key]?.asDouble()

        private fun Json.Obj.intOrNull(key: String): Int? = doubleOrNull(key)?.toInt()

        private fun Json.Obj.boolOrNull(key: String): Boolean? = this[key]?.asBoolean()

        private fun Json.Obj.nonNull(key: String): Json? = this[key]?.takeUnless { it === Json.Null }
    }
}
