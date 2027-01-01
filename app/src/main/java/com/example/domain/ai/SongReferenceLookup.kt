package com.example.domain.ai

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Pesquisa somente-leitura e segura sobre músicas/artistas citados pelo músico
 * (ex: "Lady in Red", "Calcinha Preta") usando exclusivamente hosts fixos da Wikipédia
 * (zero SSRF, zero execução de código, timeout curto com fallback gracioso).
 */
object SongReferenceLookup {

    private val RESEARCH_TRIGGERS = listOf(
        "pesquis", "basead", "com base na musica", "com base na música",
        "com base nas musicas", "com base nas músicas", "igual a musica", "igual à música",
        "estilo da banda", "estilo de ", "estilo do ", "tipo ", "referencia", "referência"
    )

    fun extractSearchQueryIfRequested(userPrompt: String): String? {
        val lower = userPrompt.lowercase()
        if (RESEARCH_TRIGGERS.none { lower.contains(it) }) return null

        // Tenta extrair o nome da música/artista após expressões comuns em português
        val patterns = listOf(
            Regex("(?:pesquis[ae]\\s+sobre\\s+(?:a\\s+m[uú]sica|a\\s+banda|o\\s+cantor|o\\s+artista)?\\s*)([^,.;\\n]+)", RegexOption.IGNORE_CASE),
            Regex("(?:basead[oa]\\s+(?:na\\s+m[uú]sica|nas\\s+m[uú]sicas|em|no|na)\\s*)([^,.;\\n]+)", RegexOption.IGNORE_CASE),
            Regex("(?:com\\s+base\\s+(?:na\\s+m[uú]sica|nas\\s+m[uú]sicas|em|no|na)\\s*)([^,.;\\n]+)", RegexOption.IGNORE_CASE)
        )
        for (regex in patterns) {
            val match = regex.find(userPrompt)?.groupValues?.getOrNull(1)?.trim()
            if (!match.isNullOrBlank() && match.length in 3..64) {
                return match.replace(Regex("^(a|o|as|os|de|da|do)\\s+", RegexOption.IGNORE_CASE), "").trim()
            }
        }
        return null
    }

    suspend fun lookupMusicalContext(userPrompt: String): String? = withContext(Dispatchers.IO) {
        val query = extractSearchQueryIfRequested(userPrompt) ?: return@withContext null
        // Tenta Wikipédia PT primeiro, depois EN (ex: "Lady in Red")
        fetchWikipediaSummary("pt", query) ?: fetchWikipediaSummary("en", query)
    }

    private fun fetchWikipediaSummary(lang: String, query: String): String? {
        if (lang != "pt" && lang != "en") return null
        return runCatching {
            val encoded = URLEncoder.encode(query.trim(), "UTF-8")
            val searchUrl = "https://$lang.wikipedia.org/w/api.php?action=opensearch&search=$encoded&limit=1&namespace=0&format=json"
            val searchBody = httpGet(searchUrl) ?: return@runCatching null
            val titleMatch = Regex("\\[\"[^\"]*\",\\[\"([^\"]+)\"").find(searchBody)?.groupValues?.getOrNull(1)
                ?: return@runCatching null
            val encodedTitle = URLEncoder.encode(titleMatch.replace(" ", "_"), "UTF-8")
            val summaryUrl = "https://$lang.wikipedia.org/api/rest_v1/page/summary/$encodedTitle"
            val summaryBody = httpGet(summaryUrl) ?: return@runCatching null
            val json = JSONObject(summaryBody)
            val extract = json.optString("extract", "").trim()
            if (extract.length < 30) return@runCatching null
            "Referência pesquisada ($titleMatch): ${extract.take(360)}"
        }.getOrNull()
    }

    private fun httpGet(urlStr: String): String? {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 3000
            readTimeout = 3500
            setRequestProperty("Accept", "application/json")
            setRequestProperty("User-Agent", "ArrangerProStyleStudio/1.0")
        }
        return try {
            if (conn.responseCode !in 200..299) return null
            BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }
}
