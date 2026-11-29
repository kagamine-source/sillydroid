package com.example.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface TavernDao {
    // Characters
    @Query("SELECT * FROM characters ORDER BY createdAt ASC")
    fun observeCharacters(): Flow<List<CharacterCardEntity>>

    @Query("SELECT * FROM characters ORDER BY createdAt ASC")
    suspend fun getAllCharactersOnce(): List<CharacterCardEntity>

    @Query("SELECT * FROM characters WHERE id = :id LIMIT 1")
    suspend fun getCharacterById(id: String): CharacterCardEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertCharacter(character: CharacterCardEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertCharacters(characters: List<CharacterCardEntity>)

    @Query("DELETE FROM characters WHERE id = :id")
    suspend fun deleteCharacter(id: String)

    @Query("DELETE FROM characters")
    suspend fun deleteAllCharacters()

    // World Info
    @Query("SELECT * FROM world_info_entries ORDER BY insertionOrder ASC, title ASC")
    fun observeWorldInfoEntries(): Flow<List<WorldInfoEntryEntity>>

    @Query("SELECT * FROM world_info_entries ORDER BY insertionOrder ASC, title ASC")
    suspend fun getAllWorldInfoOnce(): List<WorldInfoEntryEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertWorldInfo(entry: WorldInfoEntryEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertWorldInfoList(entries: List<WorldInfoEntryEntity>)

    @Query("DELETE FROM world_info_entries WHERE id = :id")
    suspend fun deleteWorldInfo(id: String)

    @Query("DELETE FROM world_info_entries")
    suspend fun deleteAllWorldInfo()

    // Prompt Presets
    @Query("SELECT * FROM prompt_presets ORDER BY id ASC")
    fun observePresets(): Flow<List<PromptPresetEntity>>

    @Query("SELECT * FROM prompt_presets ORDER BY id ASC")
    suspend fun getAllPresetsOnce(): List<PromptPresetEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertPreset(preset: PromptPresetEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertPresets(presets: List<PromptPresetEntity>)

    @Query("UPDATE prompt_presets SET isActive = CASE WHEN id = :activeId THEN 1 ELSE 0 END")
    suspend fun setActivePreset(activeId: String)

    @Query("DELETE FROM prompt_presets")
    suspend fun deleteAllPresets()

    // User Personas
    @Query("SELECT * FROM user_personas ORDER BY createdAt ASC")
    fun observePersonas(): Flow<List<UserPersona>>

    @Query("SELECT * FROM user_personas ORDER BY createdAt ASC")
    suspend fun getAllPersonasOnce(): List<UserPersona>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertPersona(persona: UserPersona)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertPersonas(personas: List<UserPersona>)

    @Query("DELETE FROM user_personas WHERE id = :id")
    suspend fun deletePersona(id: String)

    @Query("DELETE FROM user_personas")
    suspend fun deleteAllPersonas()

    // API Profiles
    @Query("SELECT * FROM api_profiles ORDER BY updatedAt DESC")
    fun observeApiProfiles(): Flow<List<ApiProfileEntity>>

    @Query("SELECT * FROM api_profiles ORDER BY updatedAt DESC")
    suspend fun getAllApiProfilesOnce(): List<ApiProfileEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertApiProfile(profile: ApiProfileEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertApiProfiles(profiles: List<ApiProfileEntity>)

    @Query("DELETE FROM api_profiles WHERE id = :id")
    suspend fun deleteApiProfile(id: String)

    @Query("DELETE FROM api_profiles")
    suspend fun deleteAllApiProfiles()

    // Chat Sessions
    @Query("SELECT * FROM chat_sessions WHERE characterId = :characterId ORDER BY updatedAt DESC")
    fun observeSessionsForCharacter(characterId: String): Flow<List<ChatSessionEntity>>

    @Query("SELECT * FROM chat_sessions WHERE characterId = :characterId ORDER BY updatedAt DESC")
    suspend fun getSessionsForCharacterOnce(characterId: String): List<ChatSessionEntity>

    @Query("SELECT * FROM chat_sessions ORDER BY updatedAt DESC")
    suspend fun getAllSessionsOnce(): List<ChatSessionEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSession(session: ChatSessionEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSessions(sessions: List<ChatSessionEntity>)

    @Query("UPDATE chat_sessions SET title = :title, updatedAt = :updatedAt WHERE id = :sessionId")
    suspend fun updateSessionTitle(sessionId: String, title: String, updatedAt: Long)

    @Query("UPDATE chat_sessions SET updatedAt = :updatedAt WHERE id = :sessionId")
    suspend fun touchSession(sessionId: String, updatedAt: Long)

    @Query("DELETE FROM chat_sessions WHERE id = :sessionId")
    suspend fun deleteSession(sessionId: String)

    @Query("DELETE FROM chat_sessions WHERE characterId = :characterId")
    suspend fun deleteSessionsForCharacter(characterId: String)

    @Query("DELETE FROM chat_sessions")
    suspend fun deleteAllSessions()

    // Chat Messages
    @Query("SELECT * FROM chat_messages WHERE sessionId = :sessionId ORDER BY timestamp ASC")
    fun observeMessagesForSession(sessionId: String): Flow<List<ChatMessageEntity>>

    @Query("SELECT * FROM chat_messages WHERE sessionId = :sessionId ORDER BY timestamp ASC")
    suspend fun getMessagesForSessionOnce(sessionId: String): List<ChatMessageEntity>

    @Query("SELECT * FROM chat_messages WHERE characterId = :characterId ORDER BY timestamp ASC")
    suspend fun getMessagesForCharacterOnce(characterId: String): List<ChatMessageEntity>

    @Query("SELECT * FROM chat_messages ORDER BY timestamp ASC")
    suspend fun getAllMessagesOnce(): List<ChatMessageEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertMessage(message: ChatMessageEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertMessages(messages: List<ChatMessageEntity>)

    @Update
    suspend fun updateMessage(message: ChatMessageEntity)

    @Query("DELETE FROM chat_messages WHERE id = :messageId")
    suspend fun deleteMessage(messageId: String)

    @Query("DELETE FROM chat_messages WHERE sessionId = :sessionId")
    suspend fun clearMessagesForSession(sessionId: String)

    @Query("DELETE FROM chat_messages WHERE characterId = :characterId")
    suspend fun clearMessagesForCharacter(characterId: String)

    @Query("DELETE FROM chat_messages")
    suspend fun deleteAllMessages()
}
