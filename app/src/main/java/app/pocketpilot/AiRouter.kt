package app.pocketpilot

object AiRouter {
    suspend fun testConnection(provider: AiProvider, apiKey: String): Result<String> = when (provider) {
        AiProvider.GEMINI -> GeminiClient.testConnection(apiKey)
        AiProvider.GROQ -> GroqClient.testConnection(apiKey)
    }

    suspend fun transcribeAudio(
        provider: AiProvider,
        apiKey: String,
        wavBytes: ByteArray,
        languageHint: String?,
        model: String,
        prompt: String? = null,
    ): String = when (provider) {
        AiProvider.GEMINI -> GeminiClient.transcribeAudio(apiKey, wavBytes, languageHint, model, prompt)
        AiProvider.GROQ -> GroqClient.transcribeAudio(apiKey, wavBytes, languageHint, model, prompt)
    }

    suspend fun chatJsonWithFallback(
        provider: AiProvider,
        apiKey: String,
        systemPrompt: String,
        userPrompt: String,
        primaryModel: String,
        fallbackModels: List<String>,
        imageBase64Jpeg: String? = null,
    ): String = when (provider) {
        AiProvider.GEMINI -> GeminiClient.chatJsonWithFallback(
            apiKey = apiKey,
            systemPrompt = systemPrompt,
            userPrompt = userPrompt,
            primaryModel = primaryModel,
            fallbackModels = fallbackModels,
            imageBase64Jpeg = imageBase64Jpeg,
        )
        AiProvider.GROQ -> GroqClient.chatJsonWithFallback(
            apiKey = apiKey,
            systemPrompt = systemPrompt,
            userPrompt = userPrompt,
            primaryModel = primaryModel,
            fallbackModels = fallbackModels,
            imageBase64Jpeg = imageBase64Jpeg,
        )
    }
}
