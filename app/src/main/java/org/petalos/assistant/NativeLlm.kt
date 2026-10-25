package org.petalos.assistant
object NativeLlm {
    init { System.loadLibrary("petal_llm") }
    interface Sink { fun onChunk(bytes: ByteArray) }
    external fun redirectDiagnostics(path: String)
    external fun create(path: String, context: Int, threads: Int, accelerated: Boolean = false, libraryDir: String = ""): Long
    external fun generate(handle: Long, input: ByteArray, maxTokens: Int, sink: Sink, chatPrompt: Boolean = false, grammar: String = "")
    external fun resetCancellation(handle: Long)
    external fun cancel(handle: Long)
    external fun destroy(handle: Long)
}
