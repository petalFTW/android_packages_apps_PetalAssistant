package org.petalos.assistant;
oneway interface IInferenceCallback {
    void onChunk(long requestId, in byte[] utf8);
    void onComplete(long requestId, long elapsedMs);
    void onError(long requestId, String message);
}
