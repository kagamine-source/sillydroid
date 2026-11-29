package com.example.data

import androidx.room.Entity
import androidx.room.PrimaryKey
import org.json.JSONArray
import org.json.JSONObject

enum class WorldInfoPosition(val label: String, val desc: String) {
    BEFORE_CHAR("角色设定前 (↑Char)", "在角色核心描述之前注入，作为宏观世界观背景"),
    AFTER_CHAR("角色设定后 (↓Char)", "紧随角色性格与场景之后注入，强化细节设定"),
    AN_TOP("作者注释旁 (Author Note)", "靠近最新对话轮次注入，对当前回复影响极强"),
    DEPTH("指定对话深度 (@Depth)", "按距离最新消息的轮数深度精确插入上下文中")
}

enum class PromptBlockType(val code: String, val badge: String) {
    MAIN_SYSTEM("MAIN_SYSTEM", "SYS"),
    WORLD_INFO_BEFORE("WORLD_INFO_BEFORE", "WI↑"),
    CHAR_DEFINITIONS("CHAR_DEFINITIONS", "CHAR"),
    USER_PERSONA("USER_PERSONA", "USER"),
    WORLD_INFO_AFTER("WORLD_INFO_AFTER", "WI↓"),
    EXAMPLES_DIALOGUE("EXAMPLES_DIALOGUE", "MES"),
    AUTHORS_NOTE("AUTHORS_NOTE", "A/N"),
    CHAT_HISTORY("CHAT_HISTORY", "CHAT"),
    POST_HISTORY_JAILBREAK("POST_HISTORY_JAILBREAK", "PHI"),
    CUSTOM_PROMPT("CUSTOM_PROMPT", "CUSTOM")
}

data class PromptBlock(
    val id: String,
    val title: String,
    val type: PromptBlockType,
    val role: String = "system", // "system", "user", "assistant"
    val enabled: Boolean = true,
    val content: String = "",
    val isMarker: Boolean = false
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("title", title)
        put("type", type.name)
        put("role", role)
        put("enabled", enabled)
        put("content", content)
        put("isMarker", isMarker)
    }

    companion object {
        fun fromJson(obj: JSONObject): PromptBlock {
            val typeStr = obj.optString("type", PromptBlockType.CUSTOM_PROMPT.name)
            val parsedType = try {
                PromptBlockType.valueOf(typeStr)
            } catch (_: Exception) {
                PromptBlockType.CUSTOM_PROMPT
            }
            return PromptBlock(
                id = obj.optString("id", "block_${System.nanoTime()}"),
                title = obj.optString("title", "提示词模块"),
                type = parsedType,
                role = obj.optString("role", "system"),
                enabled = obj.optBoolean("enabled", true),
                content = obj.optString("content", ""),
                isMarker = obj.optBoolean("isMarker", false)
            )
        }

        fun listToJson(blocks: List<PromptBlock>): String {
            val arr = JSONArray()
            blocks.forEach { arr.put(it.toJson()) }
            return arr.toString()
        }

        fun listFromJson(json: String): List<PromptBlock> {
            if (json.isBlank()) return emptyList()
            return try {
                val arr = JSONArray(json)
                (0 until arr.length()).mapNotNull { idx ->
                    arr.optJSONObject(idx)?.let { fromJson(it) }
                }
            } catch (_: Exception) {
                emptyList()
            }
        }
    }
}

@Entity(tableName = "characters")
data class CharacterCardEntity(
    @PrimaryKey val id: String,
    val name: String,
    val subtitle: String,
    val avatarResName: String,
    val customAvatarPath: String? = null,
    val description: String,
    val personality: String,
    val scenario: String,
    val firstMessage: String,
    val alternateGreetingsJson: String = "[]",
    val mesExample: String = "",
    val systemPromptOverride: String = "",
    val postHistoryInstructions: String = "",
    val creatorNotes: String = "",
    val tagsCsv: String = "",
    val accentColorHex: String = "#9B8CFF",
    val createdAt: Long = System.currentTimeMillis()
) {
    val allGreetings: List<String>
        get() {
            val extras = try {
                val arr = JSONArray(alternateGreetingsJson)
                (0 until arr.length()).mapNotNull { arr.optString(it).takeIf { s -> s.isNotBlank() } }
            } catch (_: Exception) {
                emptyList()
            }
            return listOf(firstMessage) + extras
        }

    val tags: List<String>
        get() = tagsCsv.split(",").map { it.trim() }.filter { it.isNotEmpty() }
}

@Entity(tableName = "world_info_entries")
data class WorldInfoEntryEntity(
    @PrimaryKey val id: String,
    val characterId: String? = null, // null or empty = Global World Book
    val title: String,
    val keysCsv: String,
    val secondaryKeysCsv: String = "",
    val content: String,
    val enabled: Boolean = true,
    val constant: Boolean = false,
    val position: String = WorldInfoPosition.BEFORE_CHAR.name,
    val depth: Int = 4,
    val insertionOrder: Int = 100
) {
    val primaryKeys: List<String>
        get() = keysCsv.split(",", "，").map { it.trim() }.filter { it.isNotEmpty() }

    val secondaryKeys: List<String>
        get() = secondaryKeysCsv.split(",", "，").map { it.trim() }.filter { it.isNotEmpty() }

    val positionEnum: WorldInfoPosition
        get() = try {
            WorldInfoPosition.valueOf(position)
        } catch (_: Exception) {
            WorldInfoPosition.BEFORE_CHAR
        }
}

@Entity(tableName = "prompt_presets")
data class PromptPresetEntity(
    @PrimaryKey val id: String,
    val name: String,
    val description: String,
    val isActive: Boolean = false,
    val temperature: Float = 0.92f,
    val topP: Float = 0.95f,
    val topK: Int = 40,
    val maxContextTokens: Int = 8192,
    val maxResponseTokens: Int = 600,
    val repetitionPenalty: Float = 1.08f,
    val wiScanDepth: Int = 5,
    val authorsNote: String = "",
    val authorsNoteDepth: Int = 2,
    val promptBlocksJson: String
) {
    val promptBlocks: List<PromptBlock>
        get() = PromptBlock.listFromJson(promptBlocksJson)
}

@Entity(tableName = "chat_sessions")
data class ChatSessionEntity(
    @PrimaryKey val id: String,
    val characterId: String,
    val title: String,
    val updatedAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "chat_messages")
data class ChatMessageEntity(
    @PrimaryKey val id: String,
    val characterId: String,
    val sessionId: String = "",
    val isUser: Boolean,
    val speakerName: String,
    val swipesJson: String, // JSONArray of string variants
    val activeSwipeIndex: Int = 0,
    val triggeredWorldInfoCsv: String = "",
    val timestamp: Long = System.currentTimeMillis()
) {
    val swipes: List<String>
        get() = try {
            val arr = JSONArray(swipesJson)
            val list = (0 until arr.length()).map { arr.optString(it, "") }
            if (list.isEmpty()) listOf("") else list
        } catch (_: Exception) {
            listOf(swipesJson)
        }

    val currentText: String
        get() {
            val list = swipes
            val idx = activeSwipeIndex.coerceIn(0, (list.size - 1).coerceAtLeast(0))
            return list.getOrElse(idx) { "" }
        }

    val triggeredWorldInfoTitles: List<String>
        get() = triggeredWorldInfoCsv.split("|").map { it.trim() }.filter { it.isNotEmpty() }

    companion object {
        fun encodeSwipes(list: List<String>): String {
            val arr = JSONArray()
            list.forEach { arr.put(it) }
            return arr.toString()
        }
    }
}

@Entity(tableName = "user_personas")
data class UserPersona(
    @PrimaryKey val id: String,
    val name: String,
    val title: String,
    val description: String,
    val createdAt: Long = System.currentTimeMillis()
)

enum class AiEngineMode(val label: String, val badge: String) {
    CUSTOM_OPENAI("自定义 OpenAI 兼容接口 (以拉取模型为准)", "自定义 API"),
    LOCAL_VN_DIRECTOR("离线本地测试引擎 (仅无网演示用)", "离线测试")
}

enum class ReasoningParamFormat(val label: String, val desc: String) {
    AUTO_UPSTREAM("自动匹配上游", "按 Base URL 自动匹配 OpenAI / Gemini / DeepSeek / OpenRouter 官方思考字段"),
    OPENAI_REASONING_EFFORT("reasoning_effort", "顶层发送 reasoning_effort（适配 OpenAI、Gemini OpenAI 兼容层及通用中转）"),
    DEEPSEEK_THINKING_AND_EFFORT("DeepSeek thinking", "发送 thinking:{type} 与 reasoning_effort（对齐 DeepSeek 官方接口规范）"),
    OPENROUTER_REASONING_OBJECT("OpenRouter reasoning", "发送 reasoning:{effort} / reasoning:{enabled:false}（对齐 OpenRouter 官方规范）"),
    DISABLED("禁用不传参", "请求中完全省略思考参数，交由上游默认控制")
}

const val DEFAULT_UPSTREAM_REASONING_LEVELS = "off,none,minimal,low,medium,high,xhigh,max"

fun parseReasoningLevelsCsv(csv: String): List<String> {
    val parsed = csv.split(",", "，", "\n", " ")
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .distinct()
    return if (parsed.isEmpty()) listOf("off") else parsed
}

fun formatReasoningLevelLabel(level: String): String {
    return when (level.trim().lowercase()) {
        "off", "default" -> "跟随上游默认"
        "none", "disabled" -> "none (关闭思考)"
        "minimal" -> "minimal (极低)"
        "low" -> "low (轻度)"
        "medium" -> "medium (中等)"
        "high" -> "high (深度)"
        "xhigh" -> "xhigh (超深)"
        "max" -> "max (最大)"
        else -> level.trim()
    }
}

fun formatReasoningLevelShort(level: String): String {
    return when (level.trim().lowercase()) {
        "off", "default" -> "默认"
        "none", "disabled" -> "关"
        else -> level.trim()
    }
}

@Entity(tableName = "api_profiles")
data class ApiProfileEntity(
    @PrimaryKey val id: String,
    val name: String,
    val engineMode: String = AiEngineMode.CUSTOM_OPENAI.name,
    val baseUrl: String,
    val apiKey: String,
    val model: String,
    val availableModelsJson: String = "[]",
    val streamEnabled: Boolean = true,
    val reasoningEffort: String = "off",
    val reasoningFormat: String = ReasoningParamFormat.AUTO_UPSTREAM.name,
    val reasoningLevelsCsv: String = DEFAULT_UPSTREAM_REASONING_LEVELS,
    val updatedAt: Long = System.currentTimeMillis()
) {
    val engineModeEnum: AiEngineMode
        get() = try {
            AiEngineMode.valueOf(engineMode)
        } catch (_: Exception) {
            AiEngineMode.CUSTOM_OPENAI
        }

    val reasoningFormatEnum: ReasoningParamFormat
        get() = try {
            ReasoningParamFormat.valueOf(reasoningFormat)
        } catch (_: Exception) {
            ReasoningParamFormat.AUTO_UPSTREAM
        }

    val availableModels: List<String>
        get() = try {
            val arr = JSONArray(availableModelsJson)
            (0 until arr.length()).mapNotNull { arr.optString(it).takeIf { s -> s.isNotBlank() } }
        } catch (_: Exception) {
            emptyList()
        }

    companion object {
        fun encodeModels(models: List<String>): String {
            val arr = JSONArray()
            models.distinct().forEach { arr.put(it) }
            return arr.toString()
        }
    }
}

data class ApiConnectionConfig(
    val engineMode: AiEngineMode = AiEngineMode.CUSTOM_OPENAI,
    val customBaseUrl: String = "",
    val customApiKey: String = "",
    val customModel: String = "",
    val availableCustomModels: List<String> = emptyList(),
    val streamEnabled: Boolean = true,
    val reasoningEffort: String = "off",
    val reasoningFormat: ReasoningParamFormat = ReasoningParamFormat.AUTO_UPSTREAM,
    val reasoningLevelsCsv: String = DEFAULT_UPSTREAM_REASONING_LEVELS,
    val activeProfileId: String? = null
) {
    val reasoningLevels: List<String>
        get() = parseReasoningLevelsCsv(reasoningLevelsCsv)
}


