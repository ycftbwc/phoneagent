package dev.phoneagent.app.tools

import kotlinx.serialization.json.JsonObject

data class ToolDeclarationSpec(
    val name: String,
    val description: String,
    val parametersSchema: JsonObject,
)

data class ToolCallInput(
    val id: String?,
    val name: String,
    val args: JsonObject,
)

data class ToolExecutionResult(
    val ok: Boolean,
    val output: JsonObject,
    val displaySummary: String,
    val usedBackend: String = "Native",
)

interface AgentToolDispatcher {
    fun toolDeclarations(): List<ToolDeclarationSpec>
    suspend fun executeTool(call: ToolCallInput): ToolExecutionResult
}
