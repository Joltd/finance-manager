package com.evgenltd.financemanager.importexport.historybackfill

import com.evgenltd.financemanager.common.component.IntegrationRestClient
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.kotlin.mock
import tools.jackson.databind.json.JsonMapper
import java.util.UUID

class HistoryBackfillOpenAiClientTest {

    private val mapper = JsonMapper.builder().build()
    private val client = HistoryBackfillOpenAiClient(
        apiKey = "test-key",
        rest = mock<IntegrationRestClient>(),
        mapper = mapper,
    )

    @Test
    fun `prompt - is a separate resource`() {
        val prompt = javaClass.classLoader.getResource(HistoryBackfillOpenAiClient.PROMPT)

        assertThat(prompt).isNotNull()
    }

    @Test
    fun `buildRequest - sends records with ids and requires id and every fact`() {
        val id = UUID.randomUUID()
        val request = client.buildRequest(
            listOf(HistoryBackfillItem(id = id, account = "Black (Tinkoff)", raw = "12.01 PYATEROCHKA 500")),
            systemPrompt = "system prompt",
        )

        assertThat(request["model"]).isEqualTo(HistoryBackfillOpenAiClient.MODEL)

        @Suppress("UNCHECKED_CAST")
        val input = request["input"] as List<Map<String, Any>>
        @Suppress("UNCHECKED_CAST")
        val systemContent = input[0]["content"] as List<Map<String, Any>>
        assertThat(systemContent[0]["text"]).isEqualTo("system prompt")
        @Suppress("UNCHECKED_CAST")
        val userContent = input[1]["content"] as List<Map<String, Any>>
        val records = mapper.readTree(userContent[0]["text"] as String)["records"]
        assertThat(records.size()).isEqualTo(1)
        assertThat(records[0]["id"].asString()).isEqualTo(id.toString())
        assertThat(records[0]["account"].asString()).isEqualTo("Black (Tinkoff)")
        assertThat(records[0]["raw"].asString()).isEqualTo("12.01 PYATEROCHKA 500")

        @Suppress("UNCHECKED_CAST")
        val format = (request["text"] as Map<String, Any>)["format"] as Map<String, Any>
        assertThat(format["type"]).isEqualTo("json_schema")
        assertThat(format["strict"]).isEqualTo(true)
        @Suppress("UNCHECKED_CAST")
        val items = (((format["schema"] as Map<String, Any>)["properties"] as Map<String, Any>)["results"]
            as Map<String, Any>)["items"] as Map<String, Any>
        @Suppress("UNCHECKED_CAST")
        val properties = items["properties"] as Map<String, Any>
        assertThat(properties.keys).containsExactlyInAnyOrder(
            "id", "transactionId", "mcc", "bankType", "bankCategory", "merchant", "counterparty", "purpose",
        )
        assertThat(items["required"] as List<*>).containsExactlyInAnyOrderElementsOf(properties.keys)
    }

    @Test
    fun `parseResults - reads facts, keeps nulls and drops results without id`() {
        val root = mapper.readTree(
            """
            {"results": [
              {"id": "a", "transactionId": null, "mcc": "5411", "bankType": "Purchase", "bankCategory": null,
               "merchant": "PYATEROCHKA", "counterparty": null, "purpose": null},
              {"id": null, "merchant": "lost"}
            ]}
            """
        )

        val results = client.parseResults(root)

        assertThat(results).containsExactly(
            HistoryFacts(id = "a", mcc = "5411", bankType = "Purchase", merchant = "PYATEROCHKA")
        )
    }
}
