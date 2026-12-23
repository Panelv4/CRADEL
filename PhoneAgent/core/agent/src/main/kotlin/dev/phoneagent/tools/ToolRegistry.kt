package dev.phoneagent.tools

/**
 * Registry of enabled Tier-1 native tools: exposes the schemas the model sees
 * and dispatches validated calls (required params checked before invoke).
 *
 * Pure JVM — Android tools register themselves from the platform layer.
 */
class ToolRegistry {

    private val tools = LinkedHashMap<String, NativeTool>()

    fun register(tool: NativeTool): ToolRegistry {
        tools[tool.spec.name] = tool
        return this
    }

    fun find(name: String): NativeTool? = tools[name]?.takeIf { it.spec.enabled }

    /** Schemas of enabled tools — rendered into the prompt's TOOLS section. */
    fun enabledSchemas(): List<ToolSpec> = tools.values.map { it.spec }.filter { it.enabled }

    fun isEmpty(): Boolean = tools.none { it.value.spec.enabled }

    /**
     * Validates required params then invokes the tool. Unknown or disabled tools and
     * missing params become [ToolResult.PreconditionFailed] — never a thrown error,
     * so the exact reason always reaches the model.
     */
    suspend fun dispatch(name: String, args: Map<String, Any?>): ToolResult {
        val tool = find(name)
            ?: return ToolResult.PreconditionFailed(
                ToolCodes.UNSUPPORTED_ACTION,
                "No native tool \"$name\" is registered on this device.",
                recoverable = false,
            )
        val missing = tool.spec.requiredParams.filter { key ->
            args[key] == null || (args[key] as? String)?.isBlank() == true
        }
        if (missing.isNotEmpty()) {
            return ToolResult.PreconditionFailed(
                ToolCodes.INVALID_ARGUMENTS,
                "Missing required parameter(s) for $name: ${missing.joinToString(", ")}.",
                recoverable = false,
            )
        }
        return tool.invoke(args)
    }
}
