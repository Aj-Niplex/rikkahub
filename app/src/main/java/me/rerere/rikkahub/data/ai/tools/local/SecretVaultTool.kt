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
        Ask the user to securely enter or refresh an API key or auth token in the app's local encrypted Secret Vault.
        NEVER ask the user to paste API keys, tokens, or passwords in chat messages.
        Instead, call this tool with a short uppercase alias (for example GITHUB_TOKEN or SERVICE_AUTH_KEY).
        The app opens a private masked input card for the user and stores the real secret locally without ever sharing it with you.
        You will receive only confirmation metadata and a placeholder string like {{secret:ALIAS}}.
        Pass that placeholder string into MCP tool arguments or workspace_shell commands; the app injects the real key at execution time and redacts it from all outputs.
    """.trimIndent().replace("\n", " "),
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("alias", buildJsonObject {
                    put("type", "string")
                    put(
                        "description",
                        "Short uppercase identifier for this key, e.g. GITHUB_TOKEN or WEEKLY_AUTH_KEY"
                    )
                })
                put("label", buildJsonObject {
                    put("type", "string")
                    put("description", "Optional human-friendly display name shown to the user")
                })
                put("reason", buildJsonObject {
                    put("type", "string")
                    put(
                        "description",
                        "Brief explanation of why this key is needed or why it needs to be refreshed"
                    )
                })
                put("suggested_expiry_days", buildJsonObject {
                    put("type", "integer")
                    put(
                        "description",
                        "Optional suggested expiry in days (e.g. 7 for weekly rotating keys). Omit or 0 for no expiry."
                    )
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
        List the nicknames (aliases), placeholders, and expiry status of API keys saved in the user's local Secret Vault.
        This never returns any actual secret values. Use this before calling request_secret to check whether a key is already saved or expired.
    """.trimIndent().replace("\n", " "),
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {},
            required = emptyList(),
        )
    },
    needsApproval = { false },
    execute = {
        val now = System.currentTimeMillis()
        val payload = buildJsonObject {
            put("secrets", buildJsonArray {
                secretVault.listMetadata().forEach { item ->
                    add(
                        buildJsonObject {
                            put("alias", item.alias)
                            put("label", item.label)
                            put("placeholder", item.placeholder)
                            put("updatedAtMillis", item.updatedAtMillis)
                            item.expiresAtMillis?.let { put("expiresAtMillis", it) }
                            put("isExpired", item.isExpired(now))
                        }
                    )
                }
            })
        }
        listOf(UIMessagePart.Text(payload.toString()))
    },
)
