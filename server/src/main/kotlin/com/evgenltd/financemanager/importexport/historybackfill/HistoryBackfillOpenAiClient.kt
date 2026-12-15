package com.evgenltd.financemanager.importexport.historybackfill

import com.evgenltd.financemanager.common.component.IntegrationRestClient
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Service
import org.springframework.web.util.UriComponentsBuilder
import tools.jackson.databind.JsonNode
import tools.jackson.databind.ObjectMapper
import java.nio.charset.StandardCharsets

/**
 * Model call of the history backfill (C-13), modelled on `OpenAiProvider.parse`: Responses API with a strict
 * json_schema. Kept apart from `AiProvider` so that it is deleted together with the backfill.
 */
@Service
class HistoryBackfillOpenAiClient(
    @Value("\${ai.open-ai.api-key}")
    private val apiKey: String,
    private val rest: IntegrationRestClient,
    private val mapper: ObjectMapper,
) {

    fun extract(items: List<HistoryBackfillItem>): List<HistoryFacts> {
        if (items.isEmpty()) {
            return emptyList()
        }

        val systemPrompt = javaClass.classLoader
            .getResourceAsStream(PROMPT)
            ?.bufferedReader(StandardCharsets.UTF_8)
            ?.use { it.readText() }
            ?.trim()
            ?: error("Prompt $PROMPT not found")

        val response = request(buildRequest(items, systemPrompt))
            ?: error("OpenAI request failed")
        val outputText = response.extractOutputText()
            ?: error("OpenAI response has no output text")
        return parseResults(mapper.readTree(outputText))
    }

    internal fun buildRequest(items: List<HistoryBackfillItem>, systemPrompt: String): Map<String, Any> {
        val records = items.map { mapOf("id" to it.id.toString(), "account" to it.account, "raw" to it.raw) }
        val nullableString = mapOf("type" to listOf("string", "null"))

        return mapOf(
            "model" to MODEL,
            "input" to listOf(
                mapOf(
                    "role" to "system",
                    "content" to listOf(mapOf("type" to "input_text", "text" to systemPrompt)),
                ),
                mapOf(
                    "role" to "user",
                    "content" to listOf(
                        mapOf(
                            "type" to "input_text",
                            "text" to mapper.writeValueAsString(mapOf("records" to records)),
                        )
                    ),
                ),
            ),
            "text" to mapOf(
                "format" to mapOf(
                    "type" to "json_schema",
                    "name" to "history_backfill_results",
                    "strict" to true,
                    "schema" to mapOf(
                        "type" to "object",
                        "additionalProperties" to false,
                        "properties" to mapOf(
                            "results" to mapOf(
                                "type" to "array",
                                "items" to mapOf(
                                    "type" to "object",
                                    "additionalProperties" to false,
                                    "properties" to mapOf("id" to mapOf("type" to "string")) +
                                        FACT_FIELDS.associateWith { nullableString },
                                    "required" to listOf("id") + FACT_FIELDS,
                                )
                            )
                        ),
                        "required" to listOf("results"),
                    )
                )
            ),
        )
    }

    internal fun parseResults(root: JsonNode): List<HistoryFacts> =
        root.get("results")
            ?.asSequence()
            ?.mapNotNull { node ->
                val id = node.text("id") ?: return@mapNotNull null
                HistoryFacts(
                    id = id,
                    transactionId = node.text("transactionId"),
                    mcc = node.text("mcc"),
                    bankType = node.text("bankType"),
                    bankCategory = node.text("bankCategory"),
                    merchant = node.text("merchant"),
                    counterparty = node.text("counterparty"),
                    purpose = node.text("purpose"),
                )
            }
            ?.toList()
            ?: emptyList()

    private fun JsonNode.text(field: String): String? = get(field)
        ?.takeIf { !it.isNull }
        ?.asString()

    private fun request(body: Any): JsonNode? {
        val uri = UriComponentsBuilder
            .newInstance()
            .scheme("https")
            .host("api.openai.com")
            .pathSegment("v1", "responses")
            .build()
            .toUri()

        val response = rest.post()
            .uri(uri)
            .headers { it.setBearerAuth(apiKey) }
            .body(body)
            .retrieve()
            .toEntity(JsonNode::class.java)

        if (!response.statusCode.is2xxSuccessful) {
            return null
        }

        return response.body
    }

    private fun JsonNode.extractOutputText(): String? {
        get("output_text")
            ?.takeIf { !it.isNull }
            ?.asString()
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?.let { return it }

        return get("output")
            ?.asSequence()
            ?.flatMap { output -> output.get("content")?.asSequence() ?: emptySequence() }
            ?.mapNotNull { content ->
                content.get("text")
                    ?.takeIf { !it.isNull }
                    ?.asString()
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
            }
            ?.toList()
            ?.takeIf { it.isNotEmpty() }
            ?.joinToString("\n")
    }

    internal companion object {
        const val PROMPT = "prompts/openai/history-backfill.txt"
        const val MODEL = "gpt-6-luna"
        val FACT_FIELDS = listOf(
            "transactionId",
            "mcc",
            "bankType",
            "bankCategory",
            "merchant",
            "counterparty",
            "purpose",
        )
    }

}
