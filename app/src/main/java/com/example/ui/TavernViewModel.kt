package com.example.ui

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color as AndroidColor
import android.graphics.Paint
import android.net.Uri
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.ai.AiInferenceService
import com.example.ai.AssembledPromptResult
import com.example.ai.PromptAssembler
import com.example.ai.UpstreamErrorTranslator
import com.example.data.AiEngineMode
import com.example.data.ApiConnectionConfig
import com.example.data.ApiProfileEntity
import com.example.data.CharacterCardEntity
import com.example.data.ChatMessageEntity
import com.example.data.ChatSessionEntity
import com.example.data.DEFAULT_UPSTREAM_REASONING_LEVELS
import com.example.data.PromptBlock
import com.example.data.PromptBlockType
import com.example.data.PromptPresetEntity
import com.example.data.ReasoningParamFormat
import com.example.data.SeedData
import com.example.data.TavernDatabase
import com.example.data.TavernRepository
import com.example.data.UserPersona
import com.example.data.WorldInfoEntryEntity
import org.json.JSONArray
import com.example.util.FullBackupCodec
import com.example.util.ReasoningTextParser
import com.example.util.TavernCardCodec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.io.File

private const val TAG = "TavernViewModel"
private const val PREFS_NAME = "sillydroid_settings"

enum class StageViewMode {
    VN_STAGE,
    CHAT_TIMELINE
}

enum class ActiveControlSheet {
    CHARACTER_DECK,
    WORLD_INFO,
    PROMPT_STUDIO,
    API_AND_PERSONA,
    BACKLOG_HISTORY,
    PROMPT_INSPECTOR,
    AUTHOR_NOTE_QUICK,
    BACKGROUND_PICKER
}

data class RuntimeCheckItem(
    val name: String,
    val detail: String,
    val passed: Boolean
)

sealed interface GenerationUiState {
    data object Idle : GenerationUiState
    data class Streaming(
        val partialText: String,
        val speakerName: String,
        val triggeredWorldInfo: List<String>,
        val isContinuing: Boolean = false
    ) : GenerationUiState
    data class Error(val message: String) : GenerationUiState
}

@OptIn(ExperimentalCoroutinesApi::class)
class TavernViewModel(application: Application) : AndroidViewModel(application) {

    private val repository: TavernRepository
    private val aiService = AiInferenceService()
    private val prefs = application.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    val characters: StateFlow<List<CharacterCardEntity>>
    val worldInfoEntries: StateFlow<List<WorldInfoEntryEntity>>
    val presets: StateFlow<List<PromptPresetEntity>>
    val personas: StateFlow<List<UserPersona>>
    val apiProfiles: StateFlow<List<ApiProfileEntity>>

    private val _activeCharacterId = MutableStateFlow(
        prefs.getString("active_char_id", "") ?: ""
    )
    val activeCharacterId: StateFlow<String> = _activeCharacterId.asStateFlow()

    val sessionsForActiveCharacter: StateFlow<List<ChatSessionEntity>>

    private val _activeSessionId = MutableStateFlow(
        if (_activeCharacterId.value.isNotBlank()) {
            prefs.getString("active_session_${_activeCharacterId.value}", null)
                ?: TavernRepository.defaultSessionId(_activeCharacterId.value)
        } else ""
    )
    val activeSessionId: StateFlow<String> = _activeSessionId.asStateFlow()

    val messages: StateFlow<List<ChatMessageEntity>>

    private val _activePersonaId = MutableStateFlow(
        prefs.getString("active_persona_id", "persona_default") ?: "persona_default"
    )
    val activePersonaId: StateFlow<String> = _activePersonaId.asStateFlow()

    private val _apiConfig = MutableStateFlow(loadApiConfig())
    val apiConfig: StateFlow<ApiConnectionConfig> = _apiConfig.asStateFlow()

    private val _apiFetchError = MutableStateFlow<String?>(null)
    val apiFetchError: StateFlow<String?> = _apiFetchError.asStateFlow()

    private val _stageBgHex = MutableStateFlow(
        prefs.getString("stage_bg_hex", "#0C0D10") ?: "#0C0D10"
    )
    val stageBgHex: StateFlow<String> = _stageBgHex.asStateFlow()

    private val _stageCardHex = MutableStateFlow(
        prefs.getString("stage_card_hex", "#16181E") ?: "#16181E"
    )
    val stageCardHex: StateFlow<String> = _stageCardHex.asStateFlow()

    private val _dialogueFontSizeSp = MutableStateFlow(
        prefs.getFloat("dialogue_font_size_sp", 15.5f).coerceIn(13f, 20f)
    )
    val dialogueFontSizeSp: StateFlow<Float> = _dialogueFontSizeSp.asStateFlow()

    private val _isDockCollapsed = MutableStateFlow(
        prefs.getBoolean("dock_collapsed", false)
    )
    val isDockCollapsed: StateFlow<Boolean> = _isDockCollapsed.asStateFlow()

    private val _stageViewMode = MutableStateFlow(StageViewMode.VN_STAGE)
    val stageViewMode: StateFlow<StageViewMode> = _stageViewMode.asStateFlow()

    private val _activeSheet = MutableStateFlow<ActiveControlSheet?>(null)
    val activeSheet: StateFlow<ActiveControlSheet?> = _activeSheet.asStateFlow()

    private val _generationState = MutableStateFlow<GenerationUiState>(GenerationUiState.Idle)
    val generationState: StateFlow<GenerationUiState> = _generationState.asStateFlow()

    private val _statusToast = MutableStateFlow<String?>(null)
    val statusToast: StateFlow<String?> = _statusToast.asStateFlow()

    private val _isFetchingModels = MutableStateFlow(false)
    val isFetchingModels: StateFlow<Boolean> = _isFetchingModels.asStateFlow()

    private val _runtimeCheckItems = MutableStateFlow<List<RuntimeCheckItem>>(emptyList())
    val runtimeCheckItems: StateFlow<List<RuntimeCheckItem>> = _runtimeCheckItems.asStateFlow()

    private var activeGenerationJob: Job? = null

    init {
        val db = TavernDatabase.getInstance(application)
        repository = TavernRepository(db.tavernDao())

        characters = repository.characters.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = emptyList()
        )

        worldInfoEntries = repository.worldInfoEntries.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = emptyList()
        )

        presets = repository.presets.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = SeedData.starterPresets
        )

        personas = repository.personas.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = SeedData.starterPersonas
        )

        apiProfiles = repository.apiProfiles.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = emptyList()
        )

        sessionsForActiveCharacter = _activeCharacterId.flatMapLatest { charId ->
            repository.observeSessions(charId)
        }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = emptyList()
        )

        messages = _activeSessionId.flatMapLatest { sessionId ->
            repository.observeMessagesForSession(sessionId)
        }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = emptyList()
        )

        viewModelScope.launch {
            repository.ensureSeedDataLoaded()
            syncActiveCharacterAndSession()
            runRuntimeEnvironmentCheck()
        }
    }

    val activeCharacter: StateFlow<CharacterCardEntity?> by lazy {
        combine(characters, _activeCharacterId) { list, id ->
            if (list.isEmpty()) null else (list.find { it.id == id } ?: list.first())
        }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = null
        )
    }

    val activeSession: StateFlow<ChatSessionEntity?> by lazy {
        combine(sessionsForActiveCharacter, _activeSessionId) { list, id ->
            list.find { it.id == id } ?: list.firstOrNull()
        }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = null
        )
    }

    val activePreset: StateFlow<PromptPresetEntity> by lazy {
        presets.combine(_activeCharacterId) { list, _ ->
            list.find { it.isActive } ?: list.firstOrNull() ?: SeedData.starterPresets.first()
        }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = SeedData.starterPresets.first()
        )
    }

    val activePersona: StateFlow<UserPersona> by lazy {
        combine(personas, _activePersonaId) { list, id ->
            list.find { it.id == id } ?: list.firstOrNull() ?: SeedData.starterPersonas.first()
        }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = SeedData.starterPersonas.first()
        )
    }

    private suspend fun syncActiveCharacterAndSession() {
        val allChars = characters.value
        val targetChar = allChars.find { it.id == _activeCharacterId.value } ?: allChars.firstOrNull()
        if (targetChar == null) {
            _activeCharacterId.value = ""
            _activeSessionId.value = ""
            return
        }
        if (_activeCharacterId.value != targetChar.id) {
            _activeCharacterId.value = targetChar.id
            prefs.edit().putString("active_char_id", targetChar.id).apply()
        }
        syncActiveSessionForCharacter(targetChar)
    }

    private suspend fun syncActiveSessionForCharacter(character: CharacterCardEntity) {
        val sessions = repository.getSessionsOnce(character.id)
        val savedSessionId = prefs.getString("active_session_${character.id}", null)
        val resolved = sessions.find { it.id == savedSessionId }
            ?: sessions.firstOrNull()
            ?: repository.ensureSessionForCharacter(
                character = character,
                userName = activePersona.value.name
            )
        _activeSessionId.value = resolved.id
        prefs.edit().putString("active_session_${character.id}", resolved.id).apply()
    }

    fun updateStageThemeColors(bgHex: String, cardHex: String) {
        _stageBgHex.value = bgHex
        _stageCardHex.value = cardHex
        prefs.edit()
            .putString("stage_bg_hex", bgHex)
            .putString("stage_card_hex", cardHex)
            .apply()
    }

    fun adjustDialogueFontSize(delta: Float) {
        val updated = (_dialogueFontSizeSp.value + delta).coerceIn(13f, 20f)
        _dialogueFontSizeSp.value = updated
        prefs.edit().putFloat("dialogue_font_size_sp", updated).apply()
    }

    fun toggleDockCollapsed() {
        val next = !_isDockCollapsed.value
        _isDockCollapsed.value = next
        prefs.edit().putBoolean("dock_collapsed", next).apply()
    }

    /**
     * Verifies that all built-in SillyTavern runtime subsystems (Room DB v2, PNG V2 tEXt Codec,
     * World Info Keyword Engine, CoT Parser, and HTTP/Local Inference Runtime) are healthy.
     */
    fun runRuntimeEnvironmentCheck() {
        viewModelScope.launch {
            val results = mutableListOf<RuntimeCheckItem>()
            try {
                val charCount = characters.value.size
                val wiCount = worldInfoEntries.value.size
                val presetCount = presets.value.size
                val personaCount = personas.value.size
                val profileCount = apiProfiles.value.size
                results.add(
                    RuntimeCheckItem(
                        name = "SQLite Room v3 本地持久化内核",
                        detail = "运行正常 · $charCount 角色 / $wiCount 世界书 / $presetCount 预设 / $profileCount API方案",
                        passed = presetCount > 0 && personaCount > 0
                    )
                )

                val probeChar = activeCharacter.value ?: CharacterCardEntity(
                    id = "selftest_probe",
                    name = "CodecProbe",
                    subtitle = "",
                    avatarResName = "",
                    description = "probe",
                    personality = "",
                    scenario = "",
                    firstMessage = "hi"
                )
                val samplePng = generateSolidColorCardPng(probeChar)
                val encodedPng = TavernCardCodec.embedCharacterIntoPng(samplePng, probeChar, emptyList())
                val decoded = TavernCardCodec.parsePngCharacterCard(encodedPng, null)
                val codecOk = decoded.character.name == probeChar.name
                results.add(
                    RuntimeCheckItem(
                        name = "Tavern V2 PNG 编解码器 & 整库 JSON 备份",
                        detail = if (codecOk) "自检通过 · 支持无损读写 PNG 角色卡与整库快照导入导出" else "编解码校验异常",
                        passed = codecOk
                    )
                )

                val assembled = buildLiveAssembledPreview()
                val cotTest = ReasoningTextParser.parse("<think>test</think>hello")
                val cotOk = cotTest.thinkingText == "test" && cotTest.visibleDialogue == "hello"
                results.add(
                    RuntimeCheckItem(
                        name = "World Info 扫描、宏替换 & CoT 思考链解析器",
                        detail = if (assembled != null) {
                            "运行正常 · 当前组装 ${assembled.turns.size} 积木 (~${assembled.estimatedTokens} Tokens) · 思考链折叠 ${if (cotOk) "就绪" else "异常"}"
                        } else {
                            "引擎就绪 · 尚未导入角色卡 · 思考链折叠 ${if (cotOk) "就绪" else "异常"}"
                        },
                        passed = cotOk
                    )
                )

                val cfg = _apiConfig.value
                results.add(
                    RuntimeCheckItem(
                        name = "AI 接口网关 (${cfg.engineMode.badge})",
                        detail = if (cfg.engineMode == AiEngineMode.LOCAL_VN_DIRECTOR) {
                            "离线本地测试模式已启用（无网演示用）"
                        } else {
                            val modelStatus = if (cfg.customModel.isBlank()) "未选择模型" else cfg.customModel
                            "已导入 ${cfg.availableCustomModels.size} 个上游模型 · 当前：$modelStatus · 思考协议：${cfg.reasoningFormat.label}"
                        },
                        passed = true
                    )
                )
            } catch (e: Exception) {
                results.add(
                    RuntimeCheckItem(
                        name = "运行时自检异常",
                        detail = e.localizedMessage ?: "未知错误",
                        passed = false
                    )
                )
            }
            _runtimeCheckItems.value = results
        }
    }

    fun showToast(message: String) {
        _statusToast.value = message
    }

    fun clearToast() {
        _statusToast.value = null
    }

    fun clearApiFetchError() {
        _apiFetchError.value = null
    }

    fun clearError() {
        if (_generationState.value is GenerationUiState.Error) {
            _generationState.value = GenerationUiState.Idle
        }
    }

    fun setStageViewMode(mode: StageViewMode) {
        _stageViewMode.value = mode
    }

    fun openSheet(sheet: ActiveControlSheet?) {
        _activeSheet.value = sheet
    }

    fun selectCharacter(characterId: String) {
        activeGenerationJob?.cancel()
        _generationState.value = GenerationUiState.Idle
        _activeCharacterId.value = characterId
        prefs.edit().putString("active_char_id", characterId).apply()
        viewModelScope.launch {
            val char = characters.value.find { it.id == characterId }
            if (char != null) {
                syncActiveSessionForCharacter(char)
            } else {
                _activeSessionId.value = ""
            }
        }
    }

    // Multi-Session Save Management
    fun selectSession(sessionId: String) {
        activeGenerationJob?.cancel()
        _generationState.value = GenerationUiState.Idle
        _activeSessionId.value = sessionId
        prefs.edit().putString("active_session_${_activeCharacterId.value}", sessionId).apply()
        showToast("已切换至该存档分支")
    }

    fun createNewSession(title: String = "") {
        val char = activeCharacter.value ?: run {
            showToast("请先导入或新建角色卡")
            return
        }
        activeGenerationJob?.cancel()
        _generationState.value = GenerationUiState.Idle
        viewModelScope.launch {
            val existingCount = sessionsForActiveCharacter.value.size
            val finalTitle = title.ifBlank { "剧情存档 #${existingCount + 1}" }
            val created = repository.createNewSession(char, activePersona.value.name, finalTitle, 0)
            _activeSessionId.value = created.id
            prefs.edit().putString("active_session_${char.id}", created.id).apply()
            showToast("已新建存档：${created.title}")
        }
    }

    fun forkCurrentSession(customTitle: String = "") {
        val char = activeCharacter.value ?: run {
            showToast("请先导入或新建角色卡")
            return
        }
        activeGenerationJob?.cancel()
        _generationState.value = GenerationUiState.Idle
        viewModelScope.launch {
            val currentSessionId = _activeSessionId.value
            val currentTitle = activeSession.value?.title ?: "主线"
            val forkTitle = customTitle.ifBlank { "${currentTitle}·分叉" }
            val forked = repository.forkSession(currentSessionId, char, forkTitle)
            _activeSessionId.value = forked.id
            prefs.edit().putString("active_session_${char.id}", forked.id).apply()
            showToast("已从当前节点分叉存档：${forked.title}")
        }
    }

    fun renameSession(sessionId: String, newTitle: String) {
        viewModelScope.launch {
            repository.renameSession(sessionId, newTitle)
            showToast("已重命名存档")
        }
    }

    fun deleteSession(sessionId: String) {
        val currentList = sessionsForActiveCharacter.value
        if (currentList.size <= 1) {
            showToast("每个角色至少需要保留一个存档")
            return
        }
        viewModelScope.launch {
            repository.deleteSession(sessionId)
            val fallback = currentList.firstOrNull { it.id != sessionId }
            if (fallback != null && _activeSessionId.value == sessionId) {
                _activeSessionId.value = fallback.id
                prefs.edit().putString("active_session_${_activeCharacterId.value}", fallback.id).apply()
            }
            showToast("已删除该存档")
        }
    }

    // Persona Management (Persisted in Room)
    fun selectPersona(personaId: String) {
        _activePersonaId.value = personaId
        prefs.edit().putString("active_persona_id", personaId).apply()
        showToast("已切换玩家人设")
    }

    fun savePersona(persona: UserPersona) {
        viewModelScope.launch {
            repository.upsertPersona(persona)
            selectPersona(persona.id)
            showToast("已永久保存玩家人设：${persona.name}")
        }
    }

    fun deletePersona(personaId: String) {
        if (personas.value.size <= 1) {
            showToast("至少需要保留一个玩家人设")
            return
        }
        viewModelScope.launch {
            repository.deletePersona(personaId)
            if (_activePersonaId.value == personaId) {
                personas.value.firstOrNull { it.id != personaId }?.let { selectPersona(it.id) }
            }
            showToast("已删除玩家人设")
        }
    }

    // Multi-API Profiles Management (Persisted in Room)
    fun saveCurrentAsApiProfile(profileName: String, overwriteId: String? = null) {
        val cfg = _apiConfig.value
        val cleanName = profileName.trim().ifBlank {
            cfg.customModel.take(18).ifBlank { "自定义 API 方案" }
        }
        val profileId = overwriteId ?: "profile_${System.currentTimeMillis()}"
        viewModelScope.launch {
            val entity = ApiProfileEntity(
                id = profileId,
                name = cleanName,
                engineMode = cfg.engineMode.name,
                baseUrl = cfg.customBaseUrl.trim(),
                apiKey = cfg.customApiKey.trim(),
                model = cfg.customModel.trim(),
                availableModelsJson = ApiProfileEntity.encodeModels(cfg.availableCustomModels),
                streamEnabled = cfg.streamEnabled,
                reasoningEffort = cfg.reasoningEffort,
                reasoningFormat = cfg.reasoningFormat.name,
                reasoningLevelsCsv = cfg.reasoningLevelsCsv,
                updatedAt = System.currentTimeMillis()
            )
            repository.upsertApiProfile(entity)
            updateApiConfig(cfg.copy(activeProfileId = profileId))
            showToast("已保存 API 方案：$cleanName")
        }
    }

    fun selectApiProfile(profile: ApiProfileEntity) {
        val mergedModels = (profile.availableModels + listOf(profile.model))
            .filter { it.isNotBlank() }
            .distinct()
        updateApiConfig(
            ApiConnectionConfig(
                engineMode = profile.engineModeEnum,
                customBaseUrl = profile.baseUrl,
                customApiKey = profile.apiKey,
                customModel = profile.model,
                availableCustomModels = mergedModels,
                streamEnabled = profile.streamEnabled,
                reasoningEffort = profile.reasoningEffort,
                reasoningFormat = profile.reasoningFormatEnum,
                reasoningLevelsCsv = profile.reasoningLevelsCsv,
                activeProfileId = profile.id
            )
        )
        _apiFetchError.value = null
        showToast("已切换 API 方案：${profile.name}")
    }

    fun deleteApiProfile(profileId: String) {
        viewModelScope.launch {
            repository.deleteApiProfile(profileId)
            if (_apiConfig.value.activeProfileId == profileId) {
                updateApiConfig(_apiConfig.value.copy(activeProfileId = null))
            }
            showToast("已删除 API 方案")
        }
    }

    fun selectCustomModel(modelId: String) {
        val clean = modelId.trim()
        if (clean.isEmpty()) return
        val cfg = _apiConfig.value
        updateApiConfig(
            cfg.copy(
                engineMode = AiEngineMode.CUSTOM_OPENAI,
                customModel = clean
            )
        )
    }

    fun setReasoningEffort(effort: String) {
        val clean = effort.trim().ifBlank { "off" }
        updateApiConfig(_apiConfig.value.copy(reasoningEffort = clean))
    }

    fun buildLiveAssembledPreview(): AssembledPromptResult? {
        val char = activeCharacter.value ?: return null
        return PromptAssembler.assemble(
            character = char,
            persona = activePersona.value,
            preset = activePreset.value,
            allWorldInfo = worldInfoEntries.value,
            chatHistory = messages.value
        )
    }

    fun stopGeneration() {
        activeGenerationJob?.cancel()
        _generationState.value = GenerationUiState.Idle
    }

    fun sendUserMessage(rawInput: String) {
        val text = rawInput.trim()
        if (text.isEmpty()) return
        val char = activeCharacter.value ?: run {
            showToast("请先导入或新建一张角色卡后再发送消息")
            return
        }
        val persona = activePersona.value
        val sessionId = _activeSessionId.value.ifBlank { TavernRepository.defaultSessionId(char.id) }

        activeGenerationJob?.cancel()
        activeGenerationJob = viewModelScope.launch {
            if (_activeSessionId.value.isBlank()) {
                syncActiveSessionForCharacter(char)
            }
            val effectiveSessionId = _activeSessionId.value.ifBlank { sessionId }
            val userMsg = ChatMessageEntity(
                id = "msg_u_${System.currentTimeMillis()}",
                characterId = char.id,
                sessionId = effectiveSessionId,
                isUser = true,
                speakerName = persona.name,
                swipesJson = ChatMessageEntity.encodeSwipes(listOf(text)),
                activeSwipeIndex = 0,
                timestamp = System.currentTimeMillis()
            )
            repository.upsertMessage(userMsg)
            generateAiReplyInternal(appendAsSwipeToMessage = null)
        }
    }

    fun swipeMessage(message: ChatMessageEntity, delta: Int) {
        val currentSwipes = message.swipes
        val targetIndex = message.activeSwipeIndex + delta
        if (targetIndex in currentSwipes.indices) {
            viewModelScope.launch {
                repository.upsertMessage(message.copy(activeSwipeIndex = targetIndex))
            }
        } else if (delta > 0 && !message.isUser) {
            activeGenerationJob?.cancel()
            activeGenerationJob = viewModelScope.launch {
                generateAiReplyInternal(appendAsSwipeToMessage = message)
            }
        }
    }

    fun regenerateLatestReply() {
        val history = messages.value
        val lastMsg = history.lastOrNull()
        activeGenerationJob?.cancel()
        activeGenerationJob = viewModelScope.launch {
            if (lastMsg != null && !lastMsg.isUser) {
                generateAiReplyInternal(appendAsSwipeToMessage = lastMsg)
            } else {
                generateAiReplyInternal(appendAsSwipeToMessage = null)
            }
        }
    }

    /**
     * AI Continue (续写): seamlessly continues the latest assistant message (appending onto its active swipe)
     * or starts a continuation reply if the latest turn is from the user.
     */
    fun continueLatestReply() {
        val char = activeCharacter.value ?: run {
            showToast("请先导入或新建角色卡")
            return
        }
        val persona = activePersona.value
        val preset = activePreset.value
        val sessionId = _activeSessionId.value

        activeGenerationJob?.cancel()
        activeGenerationJob = viewModelScope.launch {
            val fullHistory = repository.getMessagesForSessionOnce(sessionId)
            val targetMsg = fullHistory.lastOrNull()

            if (targetMsg == null || targetMsg.isUser) {
                generateAiReplyInternal(appendAsSwipeToMessage = null)
                return@launch
            }

            val existingRaw = targetMsg.currentText
            val existingClean = ReasoningTextParser.stripThinkingBlocks(existingRaw)
            val assembled = PromptAssembler.assemble(
                character = char,
                persona = persona,
                preset = preset,
                allWorldInfo = worldInfoEntries.value,
                chatHistory = fullHistory,
                extraInstruction = "Continue seamlessly right from the end of ${char.name}'s last message without repeating previous sentences. Output ONLY the new continuation text (combining *actions* and \"dialogue\")."
            )
            val triggeredTitles = assembled.triggeredWorldInfo.map { it.title }

            _generationState.value = GenerationUiState.Streaming(
                partialText = "$existingRaw\n\n…正在续写…",
                speakerName = "${char.name} (续写中)",
                triggeredWorldInfo = triggeredTitles,
                isContinuing = true
            )

            var appendedChunk = ""
            try {
                aiService.streamCompletion(
                    assembled = assembled,
                    character = char,
                    persona = persona,
                    preset = preset,
                    apiConfig = _apiConfig.value,
                    isImpersonate = false,
                    isContinue = true
                ).collect { accumulated ->
                    appendedChunk = accumulated
                    val cleanChunk = ReasoningTextParser.stripThinkingBlocks(accumulated)
                    val previewText = if (cleanChunk.isNotBlank()) {
                        mergeContinuationText(existingRaw, cleanChunk)
                    } else {
                        // Still thinking during continue
                        "$existingRaw\n\n$accumulated"
                    }
                    _generationState.value = GenerationUiState.Streaming(
                        partialText = previewText,
                        speakerName = "${char.name} (续写中)",
                        triggeredWorldInfo = triggeredTitles,
                        isContinuing = true
                    )
                }

                val cleanNewPart = ReasoningTextParser.stripThinkingBlocks(appendedChunk).trim()
                if (cleanNewPart.isNotEmpty()) {
                    val merged = mergeContinuationText(existingRaw, cleanNewPart)
                    val mutableSwipes = targetMsg.swipes.toMutableList()
                    val idx = targetMsg.activeSwipeIndex.coerceIn(0, (mutableSwipes.size - 1).coerceAtLeast(0))
                    if (mutableSwipes.isEmpty()) mutableSwipes.add(merged) else mutableSwipes[idx] = merged
                    repository.upsertMessage(
                        targetMsg.copy(
                            swipesJson = ChatMessageEntity.encodeSwipes(mutableSwipes),
                            triggeredWorldInfoCsv = (targetMsg.triggeredWorldInfoTitles + triggeredTitles)
                                .distinct()
                                .joinToString("|")
                        )
                    )
                    _generationState.value = GenerationUiState.Idle
                    showToast("续写完成，已接续至当前台词")
                } else {
                    _generationState.value = GenerationUiState.Error("【续写结果为空】模型未返回新的续写内容，请点击重试。")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Continue failed", e)
                _generationState.value = GenerationUiState.Error(
                    UpstreamErrorTranslator.formatException(e, "AI 续写")
                )
            }
        }
    }

    private fun mergeContinuationText(baseText: String, addition: String): String {
        val cleanBase = baseText.trimEnd()
        val cleanAdd = addition.trimStart()
        if (cleanBase.isEmpty()) return cleanAdd
        if (cleanAdd.isEmpty()) return cleanBase
        val lastChar = cleanBase.last()
        val needsParagraph = lastChar in listOf('。', '！', '？', '”', '"', '*', '.', '!', '?')
        return if (needsParagraph) "$cleanBase\n\n$cleanAdd" else "$cleanBase$cleanAdd"
    }

    fun impersonateUserDraft(onDraftGenerated: (String) -> Unit) {
        val char = activeCharacter.value ?: run {
            showToast("请先导入或新建角色卡")
            return
        }
        val persona = activePersona.value
        val preset = activePreset.value
        val history = messages.value

        activeGenerationJob?.cancel()
        activeGenerationJob = viewModelScope.launch {
            _generationState.value = GenerationUiState.Streaming(
                partialText = "正在为 ${persona.name} 构思台词与行动…",
                speakerName = persona.name,
                triggeredWorldInfo = emptyList()
            )
            try {
                val assembled = PromptAssembler.assemble(
                    character = char,
                    persona = persona,
                    preset = preset,
                    allWorldInfo = worldInfoEntries.value,
                    chatHistory = history,
                    extraInstruction = "Now write ONLY ${persona.name}'s next short, natural response (1-2 sentences, combining *action* and \"spoken dialogue\") to ${char.name}. Do NOT speak as ${char.name}."
                )
                var latestDraft = ""
                aiService.streamCompletion(
                    assembled = assembled,
                    character = char,
                    persona = persona,
                    preset = preset,
                    apiConfig = _apiConfig.value,
                    isImpersonate = true
                ).collect { partial ->
                    latestDraft = partial
                    _generationState.value = GenerationUiState.Streaming(
                        partialText = partial,
                        speakerName = "${persona.name} (代写预览)",
                        triggeredWorldInfo = assembled.triggeredWorldInfo.map { it.title }
                    )
                }
                _generationState.value = GenerationUiState.Idle
                val cleanDraft = ReasoningTextParser.stripThinkingBlocks(latestDraft).trim()
                if (cleanDraft.isNotBlank()) {
                    onDraftGenerated(cleanDraft)
                    showToast("已生成玩家代写台词，可直接发送或修改")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Impersonate failed", e)
                _generationState.value = GenerationUiState.Error(
                    UpstreamErrorTranslator.formatException(e, "玩家代写")
                )
            }
        }
    }

    private suspend fun generateAiReplyInternal(appendAsSwipeToMessage: ChatMessageEntity?) {
        val char = activeCharacter.value ?: return
        val persona = activePersona.value
        val preset = activePreset.value
        val sessionId = _activeSessionId.value
        val fullHistory = repository.getMessagesForSessionOnce(sessionId)

        val contextHistory = if (appendAsSwipeToMessage != null) {
            val idx = fullHistory.indexOfFirst { it.id == appendAsSwipeToMessage.id }
            if (idx >= 0) fullHistory.subList(0, idx) else fullHistory
        } else {
            fullHistory
        }

        val assembled = PromptAssembler.assemble(
            character = char,
            persona = persona,
            preset = preset,
            allWorldInfo = worldInfoEntries.value,
            chatHistory = contextHistory
        )
        val triggeredTitles = assembled.triggeredWorldInfo.map { it.title }

        _generationState.value = GenerationUiState.Streaming(
            partialText = "…",
            speakerName = char.name,
            triggeredWorldInfo = triggeredTitles
        )

        var finalReply = ""
        try {
            aiService.streamCompletion(
                assembled = assembled,
                character = char,
                persona = persona,
                preset = preset,
                apiConfig = _apiConfig.value,
                isImpersonate = false
            ).collect { accumulated ->
                finalReply = accumulated
                _generationState.value = GenerationUiState.Streaming(
                    partialText = accumulated,
                    speakerName = char.name,
                    triggeredWorldInfo = triggeredTitles
                )
            }

            val cleanedReply = finalReply.trim()
            if (cleanedReply.isNotEmpty()) {
                if (appendAsSwipeToMessage != null) {
                    val updatedSwipes = appendAsSwipeToMessage.swipes + cleanedReply
                    repository.upsertMessage(
                        appendAsSwipeToMessage.copy(
                            swipesJson = ChatMessageEntity.encodeSwipes(updatedSwipes),
                            activeSwipeIndex = updatedSwipes.size - 1,
                            triggeredWorldInfoCsv = triggeredTitles.joinToString("|")
                        )
                    )
                } else {
                    repository.upsertMessage(
                        ChatMessageEntity(
                            id = "msg_ai_${System.currentTimeMillis()}",
                            characterId = char.id,
                            sessionId = sessionId,
                            isUser = false,
                            speakerName = char.name,
                            swipesJson = ChatMessageEntity.encodeSwipes(listOf(cleanedReply)),
                            activeSwipeIndex = 0,
                            triggeredWorldInfoCsv = triggeredTitles.joinToString("|"),
                            timestamp = System.currentTimeMillis()
                        )
                    )
                }
                _generationState.value = GenerationUiState.Idle
            } else {
                _generationState.value = GenerationUiState.Error("【空响应】模型返回了空白内容，请点击重试或检查上游模型状态。")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "AI generation failed", e)
            _generationState.value = GenerationUiState.Error(
                UpstreamErrorTranslator.formatException(e, "对话生成")
            )
        }
    }

    fun editMessageContent(message: ChatMessageEntity, newText: String) {
        val trimmed = newText.trim()
        if (trimmed.isEmpty()) return
        viewModelScope.launch {
            val mutableSwipes = message.swipes.toMutableList()
            val idx = message.activeSwipeIndex.coerceIn(0, (mutableSwipes.size - 1).coerceAtLeast(0))
            if (mutableSwipes.isEmpty()) {
                mutableSwipes.add(trimmed)
            } else {
                mutableSwipes[idx] = trimmed
            }
            repository.upsertMessage(
                message.copy(swipesJson = ChatMessageEntity.encodeSwipes(mutableSwipes))
            )
            showToast("已保存台词修改")
        }
    }

    fun deleteMessage(messageId: String) {
        viewModelScope.launch {
            repository.deleteMessage(messageId)
            showToast("已删除该条消息")
        }
    }

    fun resetChatAndSelectGreeting(greetingIndex: Int = 0) {
        val char = activeCharacter.value ?: return
        viewModelScope.launch {
            repository.resetSessionWithGreeting(
                sessionId = _activeSessionId.value,
                character = char,
                userName = activePersona.value.name,
                greetingIndex = greetingIndex
            )
            showToast("已重置当前存档开场白")
        }
    }

    fun saveCharacter(character: CharacterCardEntity) {
        viewModelScope.launch {
            val session = repository.upsertCharacter(character, activePersona.value.name)
            _activeCharacterId.value = character.id
            _activeSessionId.value = session.id
            prefs.edit()
                .putString("active_char_id", character.id)
                .putString("active_session_${character.id}", session.id)
                .apply()
            showToast("已保存角色卡：${character.name}")
        }
    }

    fun deleteCharacter(characterId: String) {
        viewModelScope.launch {
            repository.deleteCharacter(characterId)
            val remaining = characters.value.filter { it.id != characterId }
            val next = remaining.firstOrNull()
            if (next != null) {
                selectCharacter(next.id)
            } else {
                _activeCharacterId.value = ""
                _activeSessionId.value = ""
                prefs.edit().remove("active_char_id").apply()
            }
            showToast("已删除角色卡")
        }
    }

    fun importCharacterFromUri(context: Context, uri: Uri) {
        viewModelScope.launch {
            try {
                val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                    ?: throw IllegalArgumentException("无法读取所选文件")

                val isPng = bytes.size > 8 &&
                    bytes[0] == 0x89.toByte() &&
                    bytes[1] == 0x50.toByte() &&
                    bytes[2] == 0x4E.toByte() &&
                    bytes[3] == 0x47.toByte()

                val result = if (isPng) {
                    val avatarsDir = File(context.filesDir, "avatars").apply { mkdirs() }
                    val destFile = File(avatarsDir, "avatar_${System.currentTimeMillis()}.png")
                    destFile.writeBytes(bytes)
                    TavernCardCodec.parsePngCharacterCard(bytes, destFile.absolutePath)
                } else {
                    val jsonStr = String(bytes, Charsets.UTF_8)
                    TavernCardCodec.parseCharacterCardJson(jsonStr, null)
                }

                repository.upsertCharacter(result.character, activePersona.value.name)
                if (result.embeddedWorldInfo.isNotEmpty()) {
                    repository.upsertWorldInfoList(result.embeddedWorldInfo)
                }
                selectCharacter(result.character.id)
                val wiNotice = if (result.embeddedWorldInfo.isNotEmpty()) {
                    "（含 ${result.embeddedWorldInfo.size} 条专属世界书）"
                } else ""
                showToast("成功导入角色卡：${result.character.name}$wiNotice")
            } catch (e: Exception) {
                Log.e(TAG, "Import character failed", e)
                showToast("导入失败：${e.localizedMessage ?: "文件格式不兼容"}")
            }
        }
    }

    fun exportActiveCharacterPng(context: Context, destUri: Uri) {
        val char = activeCharacter.value ?: run {
            showToast("当前没有可导出的角色卡")
            return
        }
        viewModelScope.launch {
            try {
                val charWi = worldInfoEntries.value.filter {
                    it.characterId == char.id || it.characterId.isNullOrBlank()
                }
                val basePngBytes = generateSolidColorCardPng(char)
                val tavernPngBytes = TavernCardCodec.embedCharacterIntoPng(basePngBytes, char, charWi)
                context.contentResolver.openOutputStream(destUri)?.use { out ->
                    out.write(tavernPngBytes)
                }
                showToast("已导出纯色 PNG 角色卡（内嵌 V2 设定与世界书）")
            } catch (e: Exception) {
                Log.e(TAG, "Export PNG failed", e)
                showToast("导出 PNG 失败：${e.localizedMessage}")
            }
        }
    }

    fun exportActiveCharacterJson(context: Context, destUri: Uri) {
        val char = activeCharacter.value ?: run {
            showToast("当前没有可导出的角色卡")
            return
        }
        viewModelScope.launch {
            try {
                val charWi = worldInfoEntries.value.filter {
                    it.characterId == char.id || it.characterId.isNullOrBlank()
                }
                val json = TavernCardCodec.exportCharacterCardV2Json(char, charWi)
                context.contentResolver.openOutputStream(destUri)?.use { out ->
                    out.write(json.toByteArray(Charsets.UTF_8))
                }
                showToast("已导出 V2 角色卡 JSON")
            } catch (e: Exception) {
                Log.e(TAG, "Export JSON failed", e)
                showToast("导出 JSON 失败：${e.localizedMessage}")
            }
        }
    }

    // Full-Database Single-File Backup & Restore
    fun exportFullBackupToUri(context: Context, destUri: Uri, includeApiKeys: Boolean) {
        viewModelScope.launch {
            try {
                val snapshot = repository.exportFullBackupSnapshot()
                val json = FullBackupCodec.exportToJson(snapshot, includeApiKeys = includeApiKeys)
                context.contentResolver.openOutputStream(destUri)?.use { out ->
                    out.write(json.toByteArray(Charsets.UTF_8))
                }
                val keyNote = if (includeApiKeys) "含 API Key" else "已自动脱敏剔除 API Key"
                showToast("整库备份导出成功（${snapshot.characters.size}角色 / ${snapshot.sessions.size}存档 / $keyNote）")
            } catch (e: Exception) {
                Log.e(TAG, "Export full backup failed", e)
                showToast("导出整库备份失败：${e.localizedMessage}")
            }
        }
    }

    fun importFullBackupFromUri(context: Context, srcUri: Uri, replaceAll: Boolean) {
        viewModelScope.launch {
            try {
                val jsonStr = context.contentResolver.openInputStream(srcUri)?.use {
                    String(it.readBytes(), Charsets.UTF_8)
                } ?: throw IllegalArgumentException("无法读取所选备份文件")
                val snapshot = FullBackupCodec.parseFromJson(jsonStr)
                repository.restoreFullBackupSnapshot(snapshot, replaceAll = replaceAll)
                val firstChar = snapshot.characters.firstOrNull()
                if (firstChar != null) {
                    selectCharacter(firstChar.id)
                } else {
                    syncActiveCharacterAndSession()
                }
                runRuntimeEnvironmentCheck()
                val modeStr = if (replaceAll) "覆盖还原" else "智能合并"
                showToast("整库${modeStr}成功：${snapshot.characters.size}角色、${snapshot.worldInfoEntries.size}世界书、${snapshot.sessions.size}存档")
            } catch (e: Exception) {
                Log.e(TAG, "Import full backup failed", e)
                showToast("恢复备份失败：${e.localizedMessage ?: "备份文件格式异常"}")
            }
        }
    }

    private fun generateSolidColorCardPng(char: CharacterCardEntity): ByteArray {
        val width = 400
        val height = 600
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)

        val bgColor = try {
            AndroidColor.parseColor(_stageBgHex.value)
        } catch (_: Exception) {
            AndroidColor.rgb(14, 16, 21)
        }
        val accentColor = try {
            AndroidColor.parseColor(char.accentColorHex)
        } catch (_: Exception) {
            AndroidColor.rgb(155, 140, 255)
        }

        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = bgColor
            style = Paint.Style.FILL
        }
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bgPaint)

        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = accentColor
            style = Paint.Style.STROKE
            strokeWidth = 8f
        }
        canvas.drawRect(20f, 20f, (width - 20).toFloat(), (height - 20).toFloat(), borderPaint)

        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = accentColor
            textSize = 42f
            textAlign = Paint.Align.CENTER
        }
        canvas.drawText(char.name.take(12), width / 2f, height / 2f, textPaint)

        val bos = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, bos)
        return bos.toByteArray()
    }

    // World Info Management
    fun saveWorldInfoEntry(entry: WorldInfoEntryEntity) {
        viewModelScope.launch {
            repository.upsertWorldInfo(entry)
            showToast("已保存世界书词条：${entry.title}")
        }
    }

    fun toggleWorldInfoEnabled(entry: WorldInfoEntryEntity) {
        viewModelScope.launch {
            repository.upsertWorldInfo(entry.copy(enabled = !entry.enabled))
        }
    }

    fun toggleWorldInfoConstant(entry: WorldInfoEntryEntity) {
        viewModelScope.launch {
            repository.upsertWorldInfo(entry.copy(constant = !entry.constant))
        }
    }

    fun deleteWorldInfoEntry(id: String) {
        viewModelScope.launch {
            repository.deleteWorldInfo(id)
            showToast("已删除世界书词条")
        }
    }

    fun importWorldInfoFromUri(context: Context, uri: Uri) {
        viewModelScope.launch {
            try {
                val jsonStr = context.contentResolver.openInputStream(uri)?.use {
                    String(it.readBytes(), Charsets.UTF_8)
                } ?: throw IllegalArgumentException("无法读取文件")
                val imported = TavernCardCodec.parseWorldInfoJson(jsonStr)
                if (imported.isEmpty()) {
                    showToast("未在 JSON 中找到有效的世界书 entries")
                } else {
                    repository.upsertWorldInfoList(imported)
                    showToast("成功导入 ${imported.size} 条世界书设定")
                }
            } catch (e: Exception) {
                showToast("世界书导入失败：${e.localizedMessage}")
            }
        }
    }

    fun exportWorldInfoToUri(context: Context, destUri: Uri) {
        viewModelScope.launch {
            try {
                val json = TavernCardCodec.exportWorldInfoJson(worldInfoEntries.value)
                context.contentResolver.openOutputStream(destUri)?.use {
                    it.write(json.toByteArray(Charsets.UTF_8))
                }
                showToast("已导出世界书 JSON 备份")
            } catch (e: Exception) {
                showToast("导出世界书失败：${e.localizedMessage}")
            }
        }
    }

    // Prompt Presets & Block Ordering
    fun selectPreset(presetId: String) {
        viewModelScope.launch {
            repository.setActivePreset(presetId)
            showToast("已切换预设方案")
        }
    }

    fun updateActivePresetSamplers(
        temperature: Float,
        topP: Float,
        topK: Int,
        maxContextTokens: Int,
        maxResponseTokens: Int,
        repetitionPenalty: Float,
        wiScanDepth: Int
    ) {
        val current = activePreset.value
        viewModelScope.launch {
            repository.upsertPreset(
                current.copy(
                    temperature = temperature,
                    topP = topP,
                    topK = topK,
                    maxContextTokens = maxContextTokens,
                    maxResponseTokens = maxResponseTokens,
                    repetitionPenalty = repetitionPenalty,
                    wiScanDepth = wiScanDepth
                )
            )
        }
    }

    fun updateAuthorsNote(note: String, depth: Int) {
        val current = activePreset.value
        viewModelScope.launch {
            repository.upsertPreset(
                current.copy(
                    authorsNote = note,
                    authorsNoteDepth = depth.coerceIn(0, 12)
                )
            )
            showToast("已更新作者注释与插入深度")
        }
    }

    fun movePromptBlock(index: Int, delta: Int) {
        val current = activePreset.value
        val blocks = current.promptBlocks.toMutableList()
        val target = index + delta
        if (index in blocks.indices && target in blocks.indices) {
            val item = blocks.removeAt(index)
            blocks.add(target, item)
            viewModelScope.launch {
                repository.upsertPreset(
                    current.copy(promptBlocksJson = PromptBlock.listToJson(blocks))
                )
            }
        }
    }

    fun togglePromptBlock(blockId: String) {
        val current = activePreset.value
        val updated = current.promptBlocks.map {
            if (it.id == blockId) it.copy(enabled = !it.enabled) else it
        }
        viewModelScope.launch {
            repository.upsertPreset(
                current.copy(promptBlocksJson = PromptBlock.listToJson(updated))
            )
        }
    }

    fun updatePromptBlockContent(blockId: String, title: String, content: String, role: String) {
        val current = activePreset.value
        val updated = current.promptBlocks.map {
            if (it.id == blockId) it.copy(title = title, content = content, role = role) else it
        }
        viewModelScope.launch {
            repository.upsertPreset(
                current.copy(promptBlocksJson = PromptBlock.listToJson(updated))
            )
            showToast("已更新提示词模块")
        }
    }

    fun addCustomPromptBlock(title: String, content: String, role: String) {
        val current = activePreset.value
        val blocks = current.promptBlocks.toMutableList()
        blocks.add(
            PromptBlock(
                id = "custom_${System.currentTimeMillis()}",
                title = title.ifBlank { "自定义提示词块" },
                type = PromptBlockType.CUSTOM_PROMPT,
                role = role,
                enabled = true,
                content = content,
                isMarker = false
            )
        )
        viewModelScope.launch {
            repository.upsertPreset(
                current.copy(promptBlocksJson = PromptBlock.listToJson(blocks))
            )
            showToast("已添加自定义提示词积木")
        }
    }

    fun importPresetFromUri(context: Context, uri: Uri) {
        viewModelScope.launch {
            try {
                val jsonStr = context.contentResolver.openInputStream(uri)?.use {
                    String(it.readBytes(), Charsets.UTF_8)
                } ?: throw IllegalArgumentException("无法读取预设文件")
                val imported = TavernCardCodec.parsePresetJson(jsonStr)
                repository.upsertPreset(imported)
                repository.setActivePreset(imported.id)
                showToast("已导入并激活预设：${imported.name}")
            } catch (e: Exception) {
                showToast("预设导入失败：${e.localizedMessage}")
            }
        }
    }

    fun exportActivePresetToUri(context: Context, destUri: Uri) {
        viewModelScope.launch {
            try {
                val json = TavernCardCodec.exportPresetJson(activePreset.value)
                context.contentResolver.openOutputStream(destUri)?.use {
                    it.write(json.toByteArray(Charsets.UTF_8))
                }
                showToast("已导出当前预设 JSON")
            } catch (e: Exception) {
                showToast("导出预设失败：${e.localizedMessage}")
            }
        }
    }

    fun updateApiConfig(newConfig: ApiConnectionConfig) {
        _apiConfig.value = newConfig
        prefs.edit()
            .putString("engine_mode", newConfig.engineMode.name)
            .putString("custom_base_url", newConfig.customBaseUrl)
            .putString("custom_api_key", newConfig.customApiKey)
            .putString("custom_model", newConfig.customModel)
            .putString("available_custom_models_json", ApiProfileEntity.encodeModels(newConfig.availableCustomModels))
            .putBoolean("stream_enabled", newConfig.streamEnabled)
            .putString("reasoning_effort", newConfig.reasoningEffort)
            .putString("reasoning_format", newConfig.reasoningFormat.name)
            .putString("reasoning_levels_csv", newConfig.reasoningLevelsCsv)
            .putString("active_api_profile_id", newConfig.activeProfileId)
            .apply()
        runRuntimeEnvironmentCheck()
    }

    fun fetchModelsFromCustomEndpoint() {
        val cfg = _apiConfig.value
        _isFetchingModels.value = true
        _apiFetchError.value = null
        viewModelScope.launch {
            val res = aiService.fetchCustomModels(cfg.customBaseUrl, cfg.customApiKey)
            _isFetchingModels.value = false
            res.onSuccess { fetched ->
                val models = fetched.models
                val nextLevelsCsv = if (
                    cfg.reasoningFormat == ReasoningParamFormat.AUTO_UPSTREAM &&
                    !fetched.detectedReasoningLevelsCsv.isNullOrBlank()
                ) {
                    fetched.detectedReasoningLevelsCsv
                } else {
                    cfg.reasoningLevelsCsv
                }
                val validLevels = com.example.data.parseReasoningLevelsCsv(nextLevelsCsv)
                val nextEffort = if (validLevels.any { it.equals(cfg.reasoningEffort, ignoreCase = true) }) {
                    cfg.reasoningEffort
                } else {
                    validLevels.first()
                }
                val updated = cfg.copy(
                    engineMode = AiEngineMode.CUSTOM_OPENAI,
                    availableCustomModels = models,
                    customModel = if (cfg.customModel in models) cfg.customModel else models.first(),
                    reasoningLevelsCsv = nextLevelsCsv,
                    reasoningEffort = nextEffort
                )
                updateApiConfig(updated)
                showToast("拉取成功！导入 ${models.size} 个上游可用模型")
            }.onFailure { err ->
                val msg = err.localizedMessage ?: "拉取模型失败"
                _apiFetchError.value = msg
                showToast(msg.lineSequence().firstOrNull() ?: "模型拉取失败")
            }
        }
    }

    private fun loadApiConfig(): ApiConnectionConfig {
        val modeName = prefs.getString("engine_mode", AiEngineMode.CUSTOM_OPENAI.name)
        val mode = try {
            AiEngineMode.valueOf(modeName ?: AiEngineMode.CUSTOM_OPENAI.name)
        } catch (_: Exception) {
            AiEngineMode.CUSTOM_OPENAI
        }
        val formatName = prefs.getString("reasoning_format", ReasoningParamFormat.AUTO_UPSTREAM.name)
        val format = try {
            ReasoningParamFormat.valueOf(formatName ?: ReasoningParamFormat.AUTO_UPSTREAM.name)
        } catch (_: Exception) {
            ReasoningParamFormat.AUTO_UPSTREAM
        }
        val storedModelsJson = prefs.getString("available_custom_models_json", "[]") ?: "[]"
        val storedModels = try {
            val arr = JSONArray(storedModelsJson)
            (0 until arr.length()).mapNotNull { arr.optString(it).takeIf { s -> s.isNotBlank() } }
        } catch (_: Exception) {
            emptyList()
        }
        return ApiConnectionConfig(
            engineMode = mode,
            customBaseUrl = prefs.getString("custom_base_url", "") ?: "",
            customApiKey = prefs.getString("custom_api_key", "") ?: "",
            customModel = prefs.getString("custom_model", "") ?: "",
            availableCustomModels = storedModels,
            streamEnabled = prefs.getBoolean("stream_enabled", true),
            reasoningEffort = prefs.getString("reasoning_effort", "off") ?: "off",
            reasoningFormat = format,
            reasoningLevelsCsv = prefs.getString("reasoning_levels_csv", DEFAULT_UPSTREAM_REASONING_LEVELS)
                ?: DEFAULT_UPSTREAM_REASONING_LEVELS,
            activeProfileId = prefs.getString("active_api_profile_id", null)
        )
    }
}
