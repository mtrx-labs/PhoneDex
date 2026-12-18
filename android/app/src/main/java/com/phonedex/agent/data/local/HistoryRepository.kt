package com.phonedex.agent.data.local

import com.phonedex.agent.core.AuditEntryDto
import com.phonedex.agent.di.IoDispatcher
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class HistoryRepository @Inject constructor(
    private val dao: HistoryDao,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher
) {
    val conversations: Flow<List<ConversationTurnEntity>> = dao.observeConversations()
    val executions: Flow<List<ExecutionRecordEntity>> = dao.observeExecutions()

    suspend fun saveTurn(sessionId: String, speaker: String, text: String) {
        if (text.isBlank()) return
        withContext(ioDispatcher) {
            dao.insertTurn(
                ConversationTurnEntity(
                    sessionId = sessionId,
                    speaker = speaker,
                    text = text.trim(),
                    timestampMs = System.currentTimeMillis()
                )
            )
        }
    }

    suspend fun saveAuditEntry(entry: AuditEntryDto) {
        withContext(ioDispatcher) {
            dao.insertExecution(
                ExecutionRecordEntity(
                    id = entry.id,
                    sessionId = entry.sessionId,
                    category = entry.category,
                    title = entry.title,
                    details = entry.details,
                    foregroundApp = entry.foregroundApp,
                    screenVersion = entry.screenVersion,
                    policyDecision = entry.policyDecision,
                    success = entry.success,
                    timestampMs = System.currentTimeMillis()
                )
            )
        }
    }

    suspend fun clearConversations() = withContext(ioDispatcher) { dao.clearConversations() }
    suspend fun clearExecutions() = withContext(ioDispatcher) { dao.clearExecutions() }
}
