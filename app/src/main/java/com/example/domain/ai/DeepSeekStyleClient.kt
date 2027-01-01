package com.example.domain.ai

import com.example.BuildConfig
import com.example.StyleSection
import com.squareup.moshi.Json
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL

class MissingDeepSeekApiKeyException : IllegalStateException(
    "Chave DEEPSEEK_API_KEY não configurada."
)

fun interface DeepSeekHttpTransport {
    fun postJson(url: String, apiKey: String, jsonBody: String): Pair<Int, String>
}

internal data class DeepSeekMessage(
    val role: String,
    val content: String
)

internal data class DeepSeekResponseFormat(
    val type: String = "json_object"
)

internal data class DeepSeekChatRequest(
    val model: String = "deepseek-chat",
    val messages: List<DeepSeekMessage>,
    val temperature: Double = 0.55,
    @param:Json(name = "max_tokens")
    val maxTokens: Int = 8192,
    @param:Json(name = "response_format")
    val responseFormat: DeepSeekResponseFormat = DeepSeekResponseFormat("json_object"),
    val stream: Boolean = false
)

internal data class DeepSeekChoiceMessage(
    val role: String? = null,
    val content: String? = null
)

internal data class DeepSeekChoice(
    val index: Int? = null,
    val message: DeepSeekChoiceMessage? = null,
    @param:Json(name = "finish_reason")
    val finishReason: String? = null
)

internal data class DeepSeekApiError(
    val message: String? = null,
    val type: String? = null,
    val code: String? = null
)

internal data class DeepSeekChatResponse(
    val id: String? = null,
    val choices: List<DeepSeekChoice>? = null,
    val error: DeepSeekApiError? = null
)

/**
 * Cliente HTTPS dedicado à API oficial da DeepSeek (https://api.deepseek.com/chat/completions)
 * com geração em 2 fases para evitar truncamento de JSON em estilos completos:
 * - Fase 1: Timbres (com análise acústica das ondas SoundFont), DSP Master, Editor de Bateria e MAIN_A..MAIN_D
 * - Fase 2: Viradas (FILL_A..D), BREAK, INTRO_A e ENDING_A em perfeita coesão com a Fase 1.
 */
class DeepSeekStyleClient(
    private val apiKeyProvider: () -> String = { BuildConfig.DEEPSEEK_API_KEY },
    private val transport: DeepSeekHttpTransport = DefaultDeepSeekHttpTransport
) {
    companion object {
        private const val DEEPSEEK_ENDPOINT = "https://api.deepseek.com/chat/completions"
        private const val PLACEHOLDER_KEY = "DEEPSEEK_API_KEY_DEFAULT_VALUE"
        private const val CONNECT_TIMEOUT_MS = 20_000
        private const val READ_TIMEOUT_MS = 120_000

        private val PHASE1_MAIN_SECTIONS = setOf(
            StyleSection.MAIN_A,
            StyleSection.MAIN_B,
            StyleSection.MAIN_C,
            StyleSection.MAIN_D
        )

        private val moshi: Moshi = Moshi.Builder()
            .addLast(KotlinJsonAdapterFactory())
            .build()

        private val requestAdapter = moshi.adapter(DeepSeekChatRequest::class.java)
        private val responseAdapter = moshi.adapter(DeepSeekChatResponse::class.java)

        private val DefaultDeepSeekHttpTransport = DeepSeekHttpTransport { urlStr, apiKey, jsonBody ->
            val connection = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                doInput = true
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setRequestProperty("Accept", "application/json")
                setRequestProperty("Authorization", "Bearer $apiKey")
            }
            try {
                OutputStreamWriter(connection.outputStream, Charsets.UTF_8).use { writer ->
                    writer.write(jsonBody)
                    writer.flush()
                }
                val code = connection.responseCode
                val stream = if (code in 200..299) connection.inputStream else connection.errorStream
                val body = if (stream != null) {
                    BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { it.readText() }
                } else {
                    ""
                }
                Pair(code, body)
            } finally {
                connection.disconnect()
            }
        }
    }

    fun isApiKeyConfigured(): Boolean {
        val key = apiKeyProvider().trim()
        return key.isNotEmpty() && key != PLACEHOLDER_KEY
    }

    suspend fun generateStyle(
        userPrompt: String,
        scope: AiStyleScope,
        snapshot: AiAppMusicalSnapshot = AiStyleContextBuilder.captureLiveSnapshot(),
        onProgress: (String) -> Unit = {}
    ): GeneratedStylePlan = withContext(Dispatchers.IO) {
        val cleanPrompt = userPrompt.trim()
        require(cleanPrompt.isNotEmpty()) { "Digite ou fale o pedido desejado antes de gerar." }

        val apiKey = apiKeyProvider().trim()
        if (apiKey.isEmpty() || apiKey == PLACEHOLDER_KEY) {
            throw MissingDeepSeekApiKeyException()
        }

        // Regra estrita: vozes ao vivo / MultiVoices / Harmonia SÓ são alteradas no modo VOICES_ONLY
        // ou quando o músico explicitamente menciona Right 1/2/3, Left, MultiVoice ou Harmonia!
        val allowLivePerformance = (scope == AiStyleScope.VOICES_ONLY) ||
            AiStyleContextBuilder.promptExplicitlyRequestsLiveVoices(cleanPrompt)

        // Pesquisa opcional somente-leitura sobre músicas/artistas citados (ex: "Lady in Red", "Calcinha Preta")
        val effectiveSnapshot = if (SongReferenceLookup.extractSearchQueryIfRequested(cleanPrompt) != null &&
            snapshot.songResearchSummary.isNullOrBlank()
        ) {
            onProgress("Pesquisando referência musical…")
            val summary = runCatching { SongReferenceLookup.lookupMusicalContext(cleanPrompt) }.getOrNull()
            if (!summary.isNullOrBlank()) snapshot.copy(songResearchSummary = summary) else snapshot
        } else {
            snapshot
        }

        when (scope) {
            AiStyleScope.VOICES_ONLY -> {
                onProgress("Configurando Vozes (Right 1/2/Left), MultiVoice, Harmonia e DSPs…")
                val voicesSystemPrompt = AiStyleContextBuilder.buildLiveVoicesOnlySystemPrompt(effectiveSnapshot)
                val voicesUserMessage =
                    "Pedido do músico: $cleanPrompt\n" +
                        "Monte a combinação completa de vozes (Right 1, Right 2, Left, Right 3), efeitos de harmonia, DSP Master (se pedido) e salvamento no banco de combinações em JSON compacto."
                return@withContext runPhase1WithSingleRetry(
                    apiKey = apiKey,
                    systemPrompt = voicesSystemPrompt,
                    userMessage = voicesUserMessage,
                    cleanPrompt = cleanPrompt,
                    snapshot = effectiveSnapshot,
                    applyMode = AiApplyMode.VOICES_ONLY,
                    allowLivePerformance = true
                )
            }

            AiStyleScope.REFINE_CURRENT -> {
                onProgress("Analisando ritmo atual e aplicando ajuste cirúrgico…")
                val currentStyle = effectiveSnapshot.currentStyle ?: CurrentStyleInspector.inspectCurrentStyle()
                val refineSystemPrompt = AiStyleContextBuilder.buildRefineCurrentStylePrompt(
                    snapshot = effectiveSnapshot,
                    currentStyle = currentStyle,
                    allowLivePerformance = allowLivePerformance
                )
                val refineUserMessage =
                    "Ajuste solicitado pelo músico sobre o ritmo atual: $cleanPrompt\n" +
                        "Retorne APENAS o JSON de PATCH contendo os campos/pistas/seções/quantizeActions/channelActions/timeSig/DSPs/bateria/livePerformance que precisam mudar — omita tudo que deve continuar intacto."
                return@withContext runPhase1WithSingleRetry(
                    apiKey = apiKey,
                    systemPrompt = refineSystemPrompt,
                    userMessage = refineUserMessage,
                    cleanPrompt = cleanPrompt,
                    snapshot = effectiveSnapshot,
                    applyMode = AiApplyMode.SURGICAL_PATCH,
                    allowLivePerformance = allowLivePerformance
                )
            }

            AiStyleScope.COMPLETE_CURRENT -> {
                val currentStyle = effectiveSnapshot.currentStyle ?: CurrentStyleInspector.inspectCurrentStyle()
                val preservedChannels = currentStyle.recordedChannels
                val phase1Sections = scope.sections.filter { it in PHASE1_MAIN_SECTIONS }
                    .ifEmpty { listOf(StyleSection.MAIN_A, StyleSection.MAIN_B, StyleSection.MAIN_C, StyleSection.MAIN_D) }
                val phase2Sections = scope.sections.filterNot { it in phase1Sections }

                onProgress("Etapa 1/2: Lendo swing (${currentStyle.measuredSwingPercent}%) e completando pistas faltantes…")
                val completeSystemPrompt = AiStyleContextBuilder.buildCompleteCurrentStylePrompt(
                    snapshot = effectiveSnapshot,
                    currentStyle = currentStyle,
                    targetSections = phase1Sections,
                    allowLivePerformance = allowLivePerformance
                )
                val completeUserMessage =
                    "Pedido do músico: $cleanPrompt\n" +
                        "Preserve o swing real (${currentStyle.measuredSwingPercent}%) e as pistas já gravadas (${preservedChannels.sorted().joinToString(",")}) e complete as pistas vazias e variações (${phase1Sections.joinToString(", ") { it.name }}) em JSON compacto."

                val phase1Plan = runPhase1WithSingleRetry(
                    apiKey = apiKey,
                    systemPrompt = completeSystemPrompt,
                    userMessage = completeUserMessage,
                    cleanPrompt = cleanPrompt,
                    snapshot = effectiveSnapshot,
                    applyMode = AiApplyMode.COMPLETE_PRESERVE_USER_TRACKS,
                    allowLivePerformance = allowLivePerformance,
                    preservedUserChannels = preservedChannels
                )

                val missingPhase2 = phase2Sections.filterNot { phase1Plan.sections.containsKey(it) }
                if (missingPhase2.isEmpty()) {
                    return@withContext phase1Plan
                }

                onProgress("Etapa 2/2: Compondo viradas e break no mesmo swing da gravação…")
                return@withContext runPhase2AndMerge(
                    apiKey = apiKey,
                    phase1Plan = phase1Plan,
                    missingPhase2 = missingPhase2,
                    cleanPrompt = cleanPrompt,
                    snapshot = effectiveSnapshot
                )
            }

            AiStyleScope.FULL, AiStyleScope.ESSENTIAL -> {
                val refStyle = effectiveSnapshot.referenceStyleMidi
                if (refStyle != null && effectiveSnapshot.referenceStyleMode == ReferenceStyleMode.CLONE_EXACT) {
                    onProgress("Clonando \"${refStyle.fileName}\" (${refStyle.exactSections.size} seções exatas) e escolhendo timbres/DSPs no DeepSeek…")
                    val cloneSystemPrompt = AiStyleContextBuilder.buildCloneReferenceVoiceMappingPrompt(
                        snapshot = effectiveSnapshot,
                        refProfile = refStyle,
                        allowLivePerformance = allowLivePerformance
                    )
                    val cloneUserMessage =
                        "Pedido do músico sobre a cópia exata de \"${refStyle.fileName}\": $cleanPrompt\n" +
                            "Escolha os melhores SoundFonts/timbres, mixagem, masterDsp e drumSetup para esta cópia exata em JSON compacto (omita 'sections' para manter 100% das notas exatas do arquivo, salvo se o pedido exigir editar alguma pista)."
                    val content = callDeepSeek(apiKey, cloneSystemPrompt, cloneUserMessage, temperature = 0.45)
                    return@withContext AiStyleSanitizerAndApplier.parseCloneVoiceMappingAndMerge(
                        rawJsonText = content,
                        userPrompt = cleanPrompt,
                        refProfile = refStyle,
                        snapshot = effectiveSnapshot,
                        allowLivePerformance = allowLivePerformance
                    )
                }

                val phase1Sections = scope.sections.filter { it in PHASE1_MAIN_SECTIONS }
                    .ifEmpty { scope.sections.take(4) }
                val phase2Sections = scope.sections.filterNot { it in phase1Sections }

                val totalSteps = if (phase2Sections.isNotEmpty()) 2 else 1
                val refTag = when {
                    refStyle != null -> " inspirado em ${refStyle.fileName}"
                    effectiveSnapshot.referenceAudio != null -> " baseado em ${effectiveSnapshot.referenceAudio.fileName}"
                    effectiveSnapshot.useRecordedGrooveDna && effectiveSnapshot.currentStyle?.hasAnyRecordedNotes == true ->
                        " usando DNA de velocity gravado"
                    else -> ""
                }
                onProgress("Etapa 1/$totalSteps: DeepSeek compondo Main A–D$refTag (timbres, DSPs e dinâmica ao vivo)…")

                val phase1SystemPrompt = AiStyleContextBuilder.buildPhase1SystemPrompt(
                    snapshot = effectiveSnapshot,
                    phase1Sections = phase1Sections,
                    allowLivePerformance = allowLivePerformance
                )
                val liveHint = if (allowLivePerformance) " e as vozes ao vivo/harmonia solicitadas" else " (NÃO inclua livePerformance)"
                val phase1UserMessage =
                    "Pedido do músico: $cleanPrompt\n" +
                        "Crie os timbres, DSP Master, Editor de Bateria (drumSetup)$liveHint e as variações principais " +
                        "(${phase1Sections.joinToString(", ") { it.name }}) com dinâmica expressiva de show ao vivo em JSON compacto e válido."

                val phase1Plan = runPhase1WithSingleRetry(
                    apiKey = apiKey,
                    systemPrompt = phase1SystemPrompt,
                    userMessage = phase1UserMessage,
                    cleanPrompt = cleanPrompt,
                    snapshot = effectiveSnapshot,
                    applyMode = AiApplyMode.REPLACE_FULL,
                    allowLivePerformance = allowLivePerformance
                )

                val missingPhase2 = phase2Sections.filterNot { phase1Plan.sections.containsKey(it) }
                if (missingPhase2.isEmpty()) {
                    return@withContext phase1Plan
                }

                onProgress("Etapa 2/2: Compondo Viradas (Fill A–D), Break, Intro e Ending…")
                return@withContext runPhase2AndMerge(
                    apiKey = apiKey,
                    phase1Plan = phase1Plan,
                    missingPhase2 = missingPhase2,
                    cleanPrompt = cleanPrompt,
                    snapshot = effectiveSnapshot
                )
            }
        }
    }

    private fun runPhase2AndMerge(
        apiKey: String,
        phase1Plan: GeneratedStylePlan,
        missingPhase2: List<StyleSection>,
        cleanPrompt: String,
        snapshot: AiAppMusicalSnapshot
    ): GeneratedStylePlan {
        val phase2SystemPrompt = AiStyleContextBuilder.buildPhase2SystemPrompt(
            phase1Plan = phase1Plan,
            phase2Sections = missingPhase2,
            snapshot = snapshot
        )
        val phase2UserMessage =
            "Complete o estilo \"${phase1Plan.styleName}\" (pedido original: $cleanPrompt) gerando apenas as seções " +
                "${missingPhase2.joinToString(", ") { it.name }} em JSON compacto, mantendo viradas contínuas sem buracos ou atrasos (com Bateria, Baixo e Base conduzindo até o último step)."

        val phase2SectionsMap = runCatching {
            val content2 = callDeepSeek(apiKey, phase2SystemPrompt, phase2UserMessage, temperature = 0.5)
            AiStyleSanitizerAndApplier.parseAdditionalSections(
                rawJsonText = content2,
                timeSigNumerator = phase1Plan.timeSigNumerator,
                timeSigDenominator = phase1Plan.timeSigDenominator,
                snapshot = snapshot
            )
        }.getOrElse { emptyMap() }

        if (phase2SectionsMap.isEmpty()) {
            return phase1Plan
        }

        val mergedSections = LinkedHashMap<StyleSection, GeneratedSectionPlan>()
        for (sec in StyleSection.values()) {
            val chosen = phase1Plan.sections[sec] ?: phase2SectionsMap[sec]
            if (chosen != null) {
                mergedSections[sec] = chosen
            }
        }
        return phase1Plan.copy(sections = mergedSections)
    }

    private fun runPhase1WithSingleRetry(
        apiKey: String,
        systemPrompt: String,
        userMessage: String,
        cleanPrompt: String,
        snapshot: AiAppMusicalSnapshot,
        applyMode: AiApplyMode,
        allowLivePerformance: Boolean,
        preservedUserChannels: Set<Int> = emptySet()
    ): GeneratedStylePlan {
        val requireRhythm = applyMode == AiApplyMode.REPLACE_FULL || applyMode == AiApplyMode.COMPLETE_PRESERVE_USER_TRACKS
        val content1 = callDeepSeek(apiKey, systemPrompt, userMessage, temperature = 0.52)
        val firstAttempt = runCatching {
            AiStyleSanitizerAndApplier.parseAndSanitize(
                rawJsonText = content1,
                userPrompt = cleanPrompt,
                snapshot = snapshot,
                requireRhythmSections = requireRhythm,
                applyMode = applyMode,
                allowLivePerformance = allowLivePerformance,
                preservedUserChannels = preservedUserChannels
            )
        }
        if (firstAttempt.isSuccess) {
            return firstAttempt.getOrThrow()
        }

        val retryHint = when (applyMode) {
            AiApplyMode.VOICES_ONLY ->
                "IMPORTANTE: Retorne um único objeto JSON compacto com 'livePerformance' (voices, harmony, bankSave) e 'masterDsp'."
            AiApplyMode.SURGICAL_PATCH ->
                "IMPORTANTE: Retorne um único objeto JSON compacto de patch contendo apenas os blocos a alterar (bpm, timeSigNumerator/Denominator, quantizeActions, channelActions, masterDsp, trackPatches, drumSetup, livePerformance e/ou sections)."
            AiApplyMode.REPLACE_FULL, AiApplyMode.COMPLETE_PRESERVE_USER_TRACKS ->
                "IMPORTANTE: Retorne um único objeto JSON compacto, sem texto extra, com measures=1 ou 2 coerente com as notas."
        }
        val retryMessage = "$userMessage\n$retryHint"
        val contentRetry = callDeepSeek(apiKey, systemPrompt, retryMessage, temperature = 0.35)
        return AiStyleSanitizerAndApplier.parseAndSanitize(
            rawJsonText = contentRetry,
            userPrompt = cleanPrompt,
            snapshot = snapshot,
            requireRhythmSections = requireRhythm,
            applyMode = applyMode,
            allowLivePerformance = allowLivePerformance,
            preservedUserChannels = preservedUserChannels
        )
    }

    private fun callDeepSeek(
        apiKey: String,
        systemPrompt: String,
        userMessage: String,
        temperature: Double
    ): String {
        val requestPayload = DeepSeekChatRequest(
            model = "deepseek-chat",
            messages = listOf(
                DeepSeekMessage(role = "system", content = systemPrompt),
                DeepSeekMessage(role = "user", content = userMessage)
            ),
            temperature = temperature
        )

        val requestJson = requestAdapter.toJson(requestPayload)
        val (statusCode, responseBody) = transport.postJson(DEEPSEEK_ENDPOINT, apiKey, requestJson)

        val parsedEnvelope = runCatching { responseAdapter.fromJson(responseBody) }.getOrNull()
        if (statusCode !in 200..299) {
            val apiMsg = parsedEnvelope?.error?.message?.take(180)
            val friendlyMsg = when (statusCode) {
                401 -> "Chave DEEPSEEK_API_KEY recusada (401). Verifique sua chave no painel Secrets do AI Studio."
                402 -> "Saldo insuficiente na conta DeepSeek (402). Verifique seus créditos na plataforma DeepSeek."
                429 -> "Limite de requisições da DeepSeek atingido (429). Aguarde alguns segundos e tente novamente."
                else -> "Erro na API DeepSeek ($statusCode)${if (!apiMsg.isNullOrBlank()) ": $apiMsg" else "."}"
            }
            throw IllegalStateException(friendlyMsg)
        }

        return parsedEnvelope?.choices?.firstOrNull()?.message?.content
            ?: throw IllegalStateException("A DeepSeek não retornou conteúdo musical.")
    }
}
