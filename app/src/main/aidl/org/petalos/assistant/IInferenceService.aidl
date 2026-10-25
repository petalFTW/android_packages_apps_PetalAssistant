package org.petalos.assistant;
import org.petalos.assistant.IInferenceCallback;
oneway interface IInferenceService {
    void load(String filename, int contextSize, int threads, IInferenceCallback callback);
    void loadAccelerated(String filename, int contextSize, int threads, IInferenceCallback callback);
    void generate(long requestId, String text, int maxTokens, IInferenceCallback callback);
    void chat(long requestId, String messagesJson, int maxTokens, IInferenceCallback callback);
    void chatWithTools(long requestId, String messagesJson, int maxTokens, IInferenceCallback callback);
    void chatWithGrammar(long requestId, String messagesJson, String grammar, int maxTokens, IInferenceCallback callback);
    void cancel();
    void unload();
    void unloadIfIdle();
}
