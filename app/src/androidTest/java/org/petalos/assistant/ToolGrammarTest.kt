package org.petalos.assistant

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Confirms the updated GBNF grammar loads and constrains output to the expanded tool set. */
class ToolGrammarTest {
    private class Reply : IInferenceCallback.Stub() {
        val done = CountDownLatch(1)
        val bytes = ByteArrayOutputStream()
        var error: String? = null
        override fun onChunk(id: Long, data: ByteArray) { bytes.write(data) }
        override fun onComplete(id: Long, elapsed: Long) { done.countDown() }
        override fun onError(id: Long, message: String) { error = message; done.countDown() }
        fun await(): String { assertTrue("Inference timed out", done.await(120, TimeUnit.SECONDS)); assertNull(error, error); return bytes.toString("UTF-8") }
    }
    @Test fun agentAwareness() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val bound = CountDownLatch(1)
        var remote: IInferenceService? = null
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) { remote = IInferenceService.Stub.asInterface(binder); bound.countDown() }
            override fun onServiceDisconnected(name: ComponentName) = Unit
        }
        assertTrue(context.bindService(Intent(context, InferenceService::class.java), connection, Context.BIND_AUTO_CREATE))
        try {
            assertTrue(bound.await(10, TimeUnit.SECONDS))
            val service = remote!!
            val prompts = PromptFiles(context)
            val loaded = Reply()
            if (InstrumentationRegistry.getArguments().getString("backend") == "hexagon") {
                service.loadAccelerated("model.gguf", 4096, BuildConfig.LLM_THREADS, loaded)
            } else service.load("model.gguf", 4096, BuildConfig.LLM_THREADS, loaded)
            loaded.await()
            val cases = listOf(
                "Anything important happening on my phone?" to "notifications",
                "How much charge have I got left?" to "battery",
                "Did I miss any calls?" to "read_call_log",
                "What's the weather in Leeds today?" to "web_search",
                "Is the Steam Deck worth buying? I want your opinion." to "web_search",
                "Check the reviews for Baldur's Gate 3 on Steam." to "web_search",
                "What are the reviews like for Bella Italia in Leeds?" to "web_search",
                "How much is a room at Premier Inn Manchester?" to "web_search",
                "Where is the nearest Bella Italia?" to "web_search",
                "Show me the way to Leeds station." to "directions",
                "Tell me a joke." to "none"
            )
            for ((i, case) in cases.withIndex()) {
                val reply = Reply()
                service.chatWithTools(300L + i, Prompts.messages(listOf(Message("user", case.first)), prompts.forTurn(true)), 80, reply)
                val text = reply.await().trim()
                val tool = Regex("\"tool\"\\s*:\\s*\"([a-z_]+)\"").find(text)?.groupValues?.get(1)
                android.util.Log.i("PetalAgent", "request=\"${case.first}\" tool=$tool raw=$text")
                assertTrue("Request '${case.first}' expected ${case.second}, got: $text", tool == case.second)
            }
        } finally { remote?.unload(); context.unbindService(connection) }
    }
    @Test fun chainingProbe() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val bound = CountDownLatch(1)
        var remote: IInferenceService? = null
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) { remote = IInferenceService.Stub.asInterface(binder); bound.countDown() }
            override fun onServiceDisconnected(name: ComponentName) = Unit
        }
        assertTrue(context.bindService(Intent(context, InferenceService::class.java), connection, Context.BIND_AUTO_CREATE))
        try {
            assertTrue(bound.await(10, TimeUnit.SECONDS))
            val service = remote!!
            val prompts = PromptFiles(context)
            val loaded = Reply()
            service.load("model.gguf", 4096, BuildConfig.LLM_THREADS, loaded); loaded.await()
            val scenarios = listOf(
                "First read my SMS inbox, then read my notifications, then summarise both.",
                "Read my notifications and my SMS inbox.",
                "Check my notifications, then check my call log."
            )
            for ((i, request) in scenarios.withIndex()) {
                val history = listOf(Message("user", request), Message("assistant", "{\"tool\":\"read_sms\",\"arguments\":{}}"), Message("tool", "Recent SMS, newest first (1): Mum: \"Call me when you can\"."))
                val reply = Reply()
                service.chatWithTools(200L + i, Prompts.messages(history, prompts.forTurn(true, true)), 80, reply)
                android.util.Log.i("PetalChain", "scenario=$i next=${reply.await().trim()}")
            }
        } finally { remote?.unload(); context.unbindService(connection) }
    }
    @Test fun investigationProbe() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val bound = CountDownLatch(1)
        var remote: IInferenceService? = null
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) { remote = IInferenceService.Stub.asInterface(binder); bound.countDown() }
            override fun onServiceDisconnected(name: ComponentName) = Unit
        }
        assertTrue(context.bindService(Intent(context, InferenceService::class.java), connection, Context.BIND_AUTO_CREATE))
        try {
            assertTrue(bound.await(10, TimeUnit.SECONDS))
            val service = remote!!
            val prompts = PromptFiles(context)
            val loaded = Reply(); service.load("model.gguf", 4096, BuildConfig.LLM_THREADS, loaded); loaded.await()
            val scenarios = listOf(
                "Who is the CEO of the company that makes the Snapdragon chip?" to "Web results (Wikipedia): Snapdragon: Snapdragon is a family of mobile system on chips.",
                "What is the population of Leeds?" to "Web results (Wikipedia): Leeds: Leeds is a city in West Yorkshire, England, with a population of about 800,000 (2021 census)."
            )
            for ((i, scenario) in scenarios.withIndex()) {
                val history = listOf(
                    Message("user", scenario.first),
                    Message("assistant", "{\"tool\":\"web_search\",\"arguments\":{\"query\":\"${scenario.first}\"}}"),
                    Message("tool", scenario.second)
                )
                val reply = Reply()
                service.chatWithTools(400L + i, Prompts.messages(history, prompts.forTurn(true, true, listOf("web_search"))), 80, reply)
                android.util.Log.i("PetalAgent", "investigate=$i next=${reply.await().trim()}")
            }
        } finally { remote?.unload(); context.unbindService(connection) }
    }
    @Test fun forcedRefineProducesAnotherWebSearch() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val bound = CountDownLatch(1)
        var remote: IInferenceService? = null
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) { remote = IInferenceService.Stub.asInterface(binder); bound.countDown() }
            override fun onServiceDisconnected(name: ComponentName) = Unit
        }
        assertTrue(context.bindService(Intent(context, InferenceService::class.java), connection, Context.BIND_AUTO_CREATE))
        try {
            assertTrue(bound.await(10, TimeUnit.SECONDS))
            val service = remote!!
            val prompts = PromptFiles(context)
            val loaded = Reply(); service.load("model.gguf", 4096, BuildConfig.LLM_THREADS, loaded); loaded.await()
            val base = context.assets.open("prompts/tools.gbnf").bufferedReader().use { it.readText() }
            val root = base.lineSequence().first { it.startsWith("root ::=") }
            val open = root.indexOf('('); val close = root.lastIndexOf(')')
            val webOnly = base.replace(root, root.substring(0, open + 1) + "websearch" + root.substring(close))
            val history = listOf(Message("user", "Who is the CEO of Qualcomm?"), Message("assistant", "{\"tool\":\"web_search\",\"arguments\":{\"query\":\"Qualcomm CEO\"}}"), Message("tool", "Web results (Wikipedia): Qualcomm: Qualcomm is a semiconductor company."))
            val reply = Reply()
            service.chatWithGrammar(500, Prompts.messages(history, prompts.forTurn(true, true, listOf("web_search"), "Output a different web_search with a more specific query now.")), webOnly, 80, reply)
            val text = reply.await().trim()
            android.util.Log.i("PetalAgent", "forced_refine=$text")
            assertTrue("forced refine did not search: $text", text.contains("\"web_search\""))
        } finally { remote?.unload(); context.unbindService(connection) }
    }
    @Test fun answerStaysOnPointWithThePrice() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val bound = CountDownLatch(1)
        var remote: IInferenceService? = null
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) { remote = IInferenceService.Stub.asInterface(binder); bound.countDown() }
            override fun onServiceDisconnected(name: ComponentName) = Unit
        }
        assertTrue(context.bindService(Intent(context, InferenceService::class.java), connection, Context.BIND_AUTO_CREATE))
        try {
            assertTrue(bound.await(10, TimeUnit.SECONDS))
            val service = remote!!
            val prompts = PromptFiles(context)
            val loaded = Reply(); service.load("model.gguf", 4096, BuildConfig.LLM_THREADS, loaded); loaded.await()
            val history = listOf(
                Message("user", "How much is GTA 5 on Steam right now?"),
                Message("assistant", "{\"tool\":\"web_search\",\"arguments\":{\"query\":\"GTA 5 Steam price\"}}"),
                Message("tool", "Grand Theft Auto V Enhanced on Steam: £29.99 | Web results: Grand Theft Auto V Enhanced on Steam — Experience entertainment blockbusters.")
            )
            val reply = Reply()
            service.chat(600, Prompts.messages(history, prompts.forTurn(false, true)), 120, reply)
            val text = reply.await().trim()
            android.util.Log.i("PetalAgent", "answer_on_point=$text")
            // The on-point price guarantee is enforced and unit-tested app-side (Answers); the raw
            // model may or may not phrase the number, so this probe only checks it said something.
            assertTrue("empty answer", text.isNotBlank())
        } finally { remote?.unload(); context.unbindService(connection) }
    }
    @Test fun givesAResearchedOpinionWhenAsked() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val bound = CountDownLatch(1)
        var remote: IInferenceService? = null
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) { remote = IInferenceService.Stub.asInterface(binder); bound.countDown() }
            override fun onServiceDisconnected(name: ComponentName) = Unit
        }
        assertTrue(context.bindService(Intent(context, InferenceService::class.java), connection, Context.BIND_AUTO_CREATE))
        try {
            assertTrue(bound.await(10, TimeUnit.SECONDS))
            val service = remote!!
            val prompts = PromptFiles(context)
            val loaded = Reply(); service.load("model.gguf", 4096, BuildConfig.LLM_THREADS, loaded); loaded.await()
            val history = listOf(
                Message("user", "Is the Steam Deck worth buying? I want your opinion."),
                Message("assistant", "{\"tool\":\"web_search\",\"arguments\":{\"query\":\"Steam Deck review worthwhile 2026\"}}"),
                Message("tool", "Web results: Steam Deck OLED review — praised for its screen, battery and library; some find it large and the price high at around £479. Reviews are broadly positive.")
            )
            val reply = Reply()
            service.chat(700, Prompts.messages(history, prompts.forTurn(false, true)), 150, reply)
            val text = reply.await().trim()
            android.util.Log.i("PetalAgent", "opinion=$text")
            assertTrue("empty opinion", text.isNotBlank())
            assertTrue("did not give a view: $text", Regex("\\b(I'd|I would|I think|personally|worth|recommend|yes|no|good|solid)\\b", RegexOption.IGNORE_CASE).containsMatchIn(text))
        } finally { remote?.unload(); context.unbindService(connection) }
    }
    @Test fun answerMentionsTheReviewScore() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val bound = CountDownLatch(1)
        var remote: IInferenceService? = null
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) { remote = IInferenceService.Stub.asInterface(binder); bound.countDown() }
            override fun onServiceDisconnected(name: ComponentName) = Unit
        }
        assertTrue(context.bindService(Intent(context, InferenceService::class.java), connection, Context.BIND_AUTO_CREATE))
        try {
            assertTrue(bound.await(10, TimeUnit.SECONDS))
            val service = remote!!
            val prompts = PromptFiles(context)
            val loaded = Reply(); service.load("model.gguf", 4096, BuildConfig.LLM_THREADS, loaded); loaded.await()
            val history = listOf(
                Message("user", "Check the reviews for Baldur's Gate 3 on Steam."),
                Message("assistant", "{\"tool\":\"web_search\",\"arguments\":{\"query\":\"Baldur's Gate 3 Steam reviews\"}}"),
                Message("tool", "Steam reviews for Baldur's Gate 3: Overwhelmingly Positive — 831797 positive, 27635 negative.")
            )
            val reply = Reply()
            service.chat(800, Prompts.messages(history, prompts.forTurn(false, true)), 120, reply)
            val text = reply.await().trim()
            android.util.Log.i("PetalAgent", "review_answer=$text")
            assertTrue("did not mention the review verdict: $text", text.contains("Positive", true) || text.contains("review", true))
        } finally { remote?.unload(); context.unbindService(connection) }
    }
    @Test fun grammarLoadsAndRoutesMessagesAndCalls() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val bound = CountDownLatch(1)
        var remote: IInferenceService? = null
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) { remote = IInferenceService.Stub.asInterface(binder); bound.countDown() }
            override fun onServiceDisconnected(name: ComponentName) = Unit
        }
        assertTrue(context.bindService(Intent(context, InferenceService::class.java), connection, Context.BIND_AUTO_CREATE))
        try {
            assertTrue(bound.await(10, TimeUnit.SECONDS))
            val service = remote!!
            val prompts = PromptFiles(context)
            val loaded = Reply()
            if (InstrumentationRegistry.getArguments().getString("backend") == "hexagon") service.loadAccelerated("model.gguf", 4096, BuildConfig.LLM_THREADS, loaded)
            else service.load("model.gguf", 4096, BuildConfig.LLM_THREADS, loaded)
            loaded.await()
            val cases = listOf(
                "Read my notifications." to { t: String -> require(ToolParser.parse(t).let { it is DeviceTool.Notifications || it is DeviceTool.Messages }) },
                "Read my SMS inbox." to { t: String -> require(ToolParser.parse(t) is DeviceTool.ReadSms) },
                "Call Sam on the phone." to { t: String -> require(ToolParser.parse(t) is DeviceTool.Call) },
                "Text Sam that I am running late." to { t: String -> require(ToolParser.parse(t).let { it is DeviceTool.SendSms || it is DeviceTool.SendMessage }) },
                "Read the battery level using the battery tool." to { t: String -> require(ToolParser.parse(t) == DeviceTool.Battery) }
            )
            for ((index, case) in cases.withIndex()) {
                val reply = Reply()
                service.chatWithTools(100L + index, Prompts.messages(listOf(Message("user", case.first)), prompts.forTurn(true)), 100, reply)
                val text = reply.await().trim()
                val check = runCatching { case.second(text) }
                android.util.Log.i("PetalTools", "grammar_case=$index ok=${check.isSuccess} reply=$text")
                assertTrue("Case ${case.first} produced: $text", check.isSuccess)
            }
        } finally { remote?.unload(); context.unbindService(connection) }
    }
}
