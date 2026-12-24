package me.rerere.rikkahub.data.ai.tools.local

import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import me.rerere.ai.core.InputSchema
import me.rerere.ai.core.Tool
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.secret.SecretVault

const val REQUEST_SECRET_TOOL_NAME = "request_secret"
const val LIST_SECRETS_TOOL_NAME = "list_secrets"

internal fun buildRequestSecretTool(): Tool = Tool(
    name = REQUEST_SECRET_TOOL_NAME,
    description = """
        Ask the user to securely enter or update an API key or auth token in the device's encrypted API Key Vault.
        NEVER ask the user to paste API keys, tokens, or secrets directly in chat.
        Call this tool with a short uppercase alias (for example GITHUB_TOKEN or OPENAI_API_KEY).
        The app displays a private masked input card and stores the real secret encrypted on-device without ever sharing it with you.
        You receive only confirmation metadata, its environment variable name (${'$'}ALIAS), and placeholder ({{secret:ALIAS}}).
        Saved keys are automatically available as environment variables in workspace_shell and as {{secret:ALIAS}} in MCP headers/arguments.
    """.trimIndent().replace("\n", " "),
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("alias", buildJsonObject {
                    put("type", "string")
                    put(
                        "description",
                        "Short uppercase identifier for this key, e.g. GITHUB_TOKEN or SERVICE_API_KEY"
                    )
                })
                put("label", buildJsonObject {
                    put("type", "string")
                    put("description", "Optional human-friendly display name shown to the user")
                })
                put("reason", buildJsonObject {
                    put("type", "string")
                    put("description", "Brief explanation of why this API key is needed or being updated")
                })
            },
            required = listOf("alias"),
        )
    },
    needsApproval = { true },
    execute = {
        error("request_secret tool should be handled by HITL flow")
    },
)

internal fun buildListSecretsTool(secretVault: SecretVault): Tool = Tool(
    name = LIST_SECRETS_TOOL_NAME,
    description = """
        Check which API keys are currently saved and available in the device's encrypted API Key Vault.
        Returns only key names, environment variable names (${'$'}ALIAS), placeholders ({{secret:ALIAS}}), and timestamps—never actual secret values.
        Call this first to check if a key is already available before requesting one from the user.
    """.trimIndent().replace("\n", " "),
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {},
            required = emptyList(),
        )
    },
    needsApproval = { false },
    execute = {
        val payload = buildJsonObject {
            put("secrets", buildJsonArray {
                secretVault.listMetadata().forEach { item ->
                    add(
                        buildJsonObject {
                            put("alias", item.alias)
                            put("label", item.label)
                            put("available", true)
                            put("envVar", "\$${item.envVarName}")
                            put("placeholder", item.placeholder)
                            put("updatedAtMillis", item.updatedAtMillis)
                        }
                    )
                }
            })
        }
        listOf(UIMessagePart.Text(payload.toString()))
    },
)
