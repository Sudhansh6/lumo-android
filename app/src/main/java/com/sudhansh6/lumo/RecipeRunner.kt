package com.sudhansh6.lumo

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ResultReceiver
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume

/** Where recipes live. Runtime: one Keystore-encrypted line per recipe; tests: memory. */
internal interface RecipeBook {
    fun all(): List<Recipe>
    fun get(id: String): Recipe? = all().firstOrNull { it.id == id }
    fun save(recipe: Recipe)
    fun delete(id: String)
}

internal sealed interface RecipeRun {
    data class Ok(val output: JsonElement?, val ms: Long) : RecipeRun
    data class Failed(val kind: Kind, val error: String) : RecipeRun
    enum class Kind { BROKEN, SIGNED_OUT, BUSY }
}

internal sealed interface RecipeOutcome {
    data class Ok(val output: JsonElement, val ms: Long, val recipe: Recipe) : RecipeOutcome
    data object SignedOut : RecipeOutcome
    /** No result this time. [fixing]: the recipe is being rewritten in the background. */
    data class Unavailable(val reason: String, val fixing: Boolean = false) : RecipeOutcome
}

/** The model's recipe text, or why none could be written (no consent, the page couldn't be read). */
internal data class RecipeDraft(val text: String?, val reason: String = "")

/**
 * Runs, stales and repairs recipes. A READY recipe runs with no model call. A missing or stale one, or one whose run
 * breaks (HTTP error, script error, output not matching the schema), is rewritten by [author], checked by RecipeGuard,
 * test-run on the same inputs and saved only when its output passes the schema. A rewrite that fails twice waits
 * [RETRY_MS] before another model call; its error stays visible in Sources.
 */
internal class RecipeEngine(
    private val book: RecipeBook,
    private val execute: suspend (Recipe, Map<String, String>) -> RecipeRun,
    private val author: suspend (site: String, purpose: RecipePurpose, previous: Recipe?, error: String?, inputs: Map<String, String>) -> RecipeDraft,
    private val now: () -> Long = System::currentTimeMillis,
) {
    suspend fun run(site: String, purpose: RecipePurpose, inputs: Map<String, String>, allowRepair: Boolean = true): RecipeOutcome {
        val recipe = book.get(Recipes.id(site, purpose.id))
        if (recipe == null || recipe.status != RecipeStatus.READY) return if (allowRepair) repair(site, purpose, recipe, recipe?.lastError, inputs) else RecipeOutcome.Unavailable("No ready recipe.")
        return when (val result = execute(recipe, inputs)) {
            is RecipeRun.Ok -> {
                val problem = RecipeSchemas.problem(purpose.id, result.output)
                if (problem == null) {
                    val ran = recipe.copy(lastRun = now(), lastMs = result.ms, lastError = "")
                    book.save(ran)
                    RecipeOutcome.Ok(result.output!!, result.ms, ran)
                } else if (allowRepair) broke(site, purpose, recipe, "Output didn't match: $problem", inputs) else RecipeOutcome.Unavailable("No verified result.")
            }
            is RecipeRun.Failed -> when (result.kind) {
                RecipeRun.Kind.SIGNED_OUT -> { book.save(recipe.copy(lastRun = now(), lastError = result.error)); RecipeOutcome.SignedOut }
                RecipeRun.Kind.BUSY -> RecipeOutcome.Unavailable(result.error)
                RecipeRun.Kind.BROKEN -> if (allowRepair) broke(site, purpose, recipe, result.error, inputs) else RecipeOutcome.Unavailable(result.error)
            }
        }
    }

    private suspend fun broke(site: String, purpose: RecipePurpose, recipe: Recipe, error: String, inputs: Map<String, String>): RecipeOutcome {
        val stale = recipe.copy(status = RecipeStatus.STALE, lastRun = now(), lastError = error)
        book.save(stale)
        return repair(site, purpose, stale, error, inputs)
    }

    /** Writes a working recipe for these inputs, or records why not. Its verifying run is this request's result. */
    suspend fun repair(site: String, purpose: RecipePurpose, previous: Recipe?, error: String?, inputs: Map<String, String>): RecipeOutcome {
        val base = previous ?: Recipe(site, purpose.id, purpose.inputs, emptyList(), "", purpose.output, version = 0, status = RecipeStatus.STALE)
        if (base.retryAfter > now()) return RecipeOutcome.Unavailable(base.lastError)
        book.save(base.copy(status = RecipeStatus.FIXING))
        var lastError = error
        var last: Recipe? = previous?.takeIf { it.steps.isNotEmpty() }
        repeat(ATTEMPTS) {
            val draft = try { author(site, purpose, last, lastError, inputs) } catch (c: CancellationException) { throw c } catch (e: Exception) { RecipeDraft(null, "Lumo couldn't reach the model.") }
            val text = draft.text ?: return gaveUp(base, draft.reason)
            val candidate = Recipes.fromModel(text, site, purpose, base.version + 1)
            if (candidate == null) { lastError = "The answer was not a recipe JSON object."; return@repeat }
            last = candidate
            val problems = RecipeGuard.problems(candidate)
            if (problems.isNotEmpty()) { lastError = "Refused by Lumo's rules: " + problems.take(3).joinToString("; "); return@repeat }
            when (val result = execute(candidate.copy(status = RecipeStatus.READY), inputs)) {
                is RecipeRun.Ok -> {
                    val problem = RecipeSchemas.problem(purpose.id, result.output)
                    if (problem == null) {
                        val at = now()
                        val saved = candidate.copy(status = RecipeStatus.READY, lastVerified = at, lastRun = at, lastMs = result.ms, lastError = "", retryAfter = 0L)
                        book.save(saved)
                        return RecipeOutcome.Ok(result.output!!, result.ms, saved)
                    }
                    lastError = "Output didn't match: $problem"
                }
                is RecipeRun.Failed -> {
                    if (result.kind == RecipeRun.Kind.SIGNED_OUT) { book.save(base.copy(status = RecipeStatus.STALE, lastError = result.error)); return RecipeOutcome.SignedOut }
                    if (result.kind == RecipeRun.Kind.BUSY) { book.save(base.copy(status = RecipeStatus.STALE)); return RecipeOutcome.Unavailable(result.error) }
                    lastError = result.error
                }
            }
        }
        return gaveUp(base, "Couldn't write a working recipe: ${lastError.orEmpty()}")
    }

    private fun gaveUp(base: Recipe, reason: String): RecipeOutcome {
        book.save(base.copy(status = RecipeStatus.FAILED, lastError = reason.take(300), retryAfter = now() + RETRY_MS))
        return RecipeOutcome.Unavailable(reason)
    }

    companion object {
        const val ATTEMPTS = 2
        const val RETRY_MS = 6 * 60 * 60_000L
    }
}

/** recipes/recipes.jsonl: one Keystore-encrypted recipe per line. Changes publish "recipes.changed". */
internal class RecipeStore(private val context: Context) : RecipeBook {
    private val file get() = File(File(context.filesDir, "recipes").apply { mkdirs() }, "recipes.jsonl")

    override fun all(): List<Recipe> = synchronized(lock) {
        runCatching { file.takeIf { it.exists() }?.readLines().orEmpty() }.getOrDefault(emptyList())
            .mapNotNull { line -> SettingsStore.decryptContextRecord(line)?.let(Recipes::decode) }
    }

    private fun write(recipes: List<Recipe>) {
        val tmp = File(file.parentFile, "recipes.jsonl.tmp")
        tmp.writeText(recipes.joinToString("") { SettingsStore.encryptContextRecord(Recipes.encode(it)) + "\n" })
        if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
    }

    override fun save(recipe: Recipe) {
        synchronized(lock) { write(all().filter { it.id != recipe.id } + recipe) }
        LumoBus.publish("recipes.changed", "id" to recipe.id, "status" to recipe.status.name)
    }

    override fun delete(id: String) {
        synchronized(lock) { write(all().filter { it.id != id }) }
        LumoBus.publish("recipes.changed", "id" to id, "status" to "DELETED")
    }

    companion object { private val lock = Any() }
}

/** Main-process client for ConnectorRecipeService (:connector_web). */
internal object RecipeWebClient {
    // The connector process has one WebView. In particular, two services quoting the same trip must not evict each other.
    private val reader = Mutex()
    private val main by lazy { Handler(Looper.getMainLooper()) }

    private suspend fun call(context: Context, timeoutMs: Long, fill: (Intent) -> Unit): Bundle? = withTimeoutOrNull(timeoutMs) {
        suspendCancellableCoroutine { cont ->
            val receiver = object : ResultReceiver(main) {
                override fun onReceiveResult(resultCode: Int, resultData: Bundle?) { if (cont.isActive) cont.resume(resultData) }
            }
            val intent = Intent(context, ConnectorRecipeService::class.java).putExtra(ConnectorRecipeService.EXTRA_RECEIVER, receiver).also(fill)
            runCatching { ContextCompat.startForegroundService(context, intent) }.onFailure {
                LumoLog.record(LogEvent.WEB_SYNC_FAILED, failure = it)
                if (cont.isActive) cont.resume(null)
            }
        }
    }

    /** Renderer recovery is independent of recipe recovery. Retry once with a fresh reader. */
    private suspend fun withReaderRetry(context: Context, timeoutMs: Long, fill: (Intent) -> Unit): Bundle? = reader.withLock {
        val result = call(context, timeoutMs, fill)
        if (result?.getString(ConnectorRecipeService.RESULT_KIND) != ConnectorRecipeService.KIND_RENDERER_GONE) return@withLock result
        delay(ReaderCrash.BACKOFF_MS)
        call(context, timeoutMs, fill)
    }

    suspend fun run(context: Context, recipe: Recipe, inputs: Map<String, String>): RecipeRun {
        val bundle = withReaderRetry(context, 40_000L) {
            it.putExtra(ConnectorRecipeService.EXTRA_MODE, ConnectorRecipeService.MODE_RUN)
                .putExtra(ConnectorRecipeService.EXTRA_SITE, recipe.site)
                .putExtra(ConnectorRecipeService.EXTRA_RECIPE, Recipes.encode(recipe))
                .putExtra(ConnectorRecipeService.EXTRA_INPUTS, JsonObject(inputs.mapValues { v -> JsonPrimitive(v.value) }).toString())
        } ?: return RecipeRun.Failed(RecipeRun.Kind.BUSY, "Lumo's web reader didn't answer.")
        val error = bundle.getString(ConnectorRecipeService.RESULT_ERROR).orEmpty()
        return when (bundle.getString(ConnectorRecipeService.RESULT_KIND)) {
            ConnectorRecipeService.KIND_OK -> RecipeRun.Ok(
                bundle.getString(ConnectorRecipeService.RESULT_OUTPUT)?.let { runCatching { Json.parseToJsonElement(it) }.getOrNull() },
                bundle.getLong(ConnectorRecipeService.RESULT_MS)
            )
            ConnectorRecipeService.KIND_SIGNED_OUT -> RecipeRun.Failed(RecipeRun.Kind.SIGNED_OUT, error)
            ConnectorRecipeService.KIND_BROKEN -> RecipeRun.Failed(RecipeRun.Kind.BROKEN, error)
            else -> RecipeRun.Failed(RecipeRun.Kind.BUSY, error)
        }
    }

    /** The structure-only skeleton of [url] on [site] (RecipeSkeleton), or null. */
    suspend fun inspect(context: Context, site: String, url: String): String? = withReaderRetry(context, 60_000L) {
        it.putExtra(ConnectorRecipeService.EXTRA_MODE, ConnectorRecipeService.MODE_INSPECT)
            .putExtra(ConnectorRecipeService.EXTRA_SITE, site).putExtra(ConnectorRecipeService.EXTRA_URL, url)
    }?.takeIf { it.getString(ConnectorRecipeService.RESULT_KIND) == ConnectorRecipeService.KIND_OK }?.getString(ConnectorRecipeService.RESULT_SKELETON)
}

/**
 * Writes a recipe with the configured Home provider, only with the separate "Site structure for recipes" grant. It
 * sends the task, the rules and the page's structure-only skeleton (re-checked by the privacy guard); never page text,
 * cookies or the user's places.
 */
internal object RecipeAuthor {
    fun consentProblem(context: Context): String? {
        val consent = SettingsStore.cloudConsent(context)
        val settings = SettingsStore.read(context)
        return gate(consent, AiProviderKind.OPENROUTER, AiRouter.automaticRoute(settings) != null)
    }

    internal fun gate(consent: CloudConsent, provider: AiProviderKind, configured: Boolean): String? = when {
        !consent.enabled || CloudSource.WEB_RECIPES !in consent.sources || provider !in consent.providers ->
            "Allow site structure and the background provider in Settings → Privacy to repair website readers."
        !configured -> "Set up the background provider in Settings → AI to repair website readers."
        else -> null
    }

    /** The page the recipe starts from, for inspection. */
    fun startUrl(site: String, purpose: RecipePurpose, inputs: Map<String, String>): String {
        if (purpose.id == Recipes.RIDE_QUOTES.id) {
            val pickup = inputs["pickup_lat"]?.toDoubleOrNull()?.let { lat -> inputs["pickup_lng"]?.toDoubleOrNull()?.let { LatLng(lat, it) } }
            val drop = inputs["drop_lat"]?.toDoubleOrNull()?.let { lat -> inputs["drop_lng"]?.toDoubleOrNull()?.let { LatLng(lat, it) } }
            val service = RideCompare.services.firstOrNull { s -> s.web?.let(Recipes::origin) == site }
            if (service != null && pickup != null && drop != null) RideCompare.quoteUrl(service, pickup, drop)?.let { return it }
        }
        return "$site/"
    }

    fun instructions(site: String, purpose: RecipePurpose, previous: Recipe?, error: String?): String = buildString {
        appendLine("You write Lumo recipes: small declarative scripts that read one thing from ONE website the user is signed in to, so Lumo can")
        appendLine("run them later in the background with no model call. Site: $site. Task: ${purpose.label}.")
        appendLine("Inputs (use as {{name}} placeholders in step urls, headers and bodies): ${purpose.inputs.joinToString(", ")}.")
        appendLine("Return ONLY a JSON object: {\"steps\":[…],\"extract\":\"…\"}. Steps (at most ${RecipeGuard.MAX_STEPS}), each one of:")
        appendLine("  {\"type\":\"load\",\"url\":\"/path?lat={{drop_lat}}\"} opens a page of this site only. All loads come before any fetch.")
        appendLine("  {\"type\":\"wait\",\"selector\":\"css\",\"timeoutMs\":8000} waits for an element (at most 15000 ms).")
        appendLine("  {\"type\":\"fetch\",\"method\":\"GET|POST\",\"url\":\"/endpoint\",\"headers\":{\"content-type\":\"application/json\"},\"body\":\"…{{pickup_lat}}…\",\"saveAs\":\"fares\"}")
        appendLine("    calls an endpoint the site's own web app calls, from the page with the user's session. Prefer this when the structure")
        appendLine("    shows a JSON endpoint holding the answer: it is fastest. With no load step Lumo opens /robots.txt first so fetches are same-origin.")
        appendLine("\"extract\" is the BODY of function(input, responses): input holds the inputs as strings; responses[saveAs] is {status, body} with")
        appendLine("body as text (use JSON.parse). It may read document (querySelector, textContent). It must not click, submit, navigate, store,")
        appendLine("or use the network. It must return exactly: ${purpose.schema}")
        appendLine("Never book, request, confirm, schedule or pay for anything, and never send a GraphQL mutation. Never set cookie or authorization headers.")
        appendLine("The site structure (the user's message) has user data removed: <s:N> is a string of N characters, <n> a number, <bool> a boolean,")
        appendLine("<v> a query value, :id a path id, <k> a key. Rebuild requests from it, e.g. replay a GraphQL query with variables from the inputs.")
        if (previous != null && previous.steps.isNotEmpty()) {
            appendLine("The previous recipe (version ${previous.version}) stopped working: ${error.orEmpty().replace(Regex("\"[^\"]{0,80}\""), "\"…\"").take(240)}")
            appendLine("Previous recipe: " + Recipes.encode(previous.copy(lastError = "")).take(6_000))
            appendLine("Fix it.")
        } else if (!error.isNullOrBlank()) appendLine("A previous attempt failed: ${error.take(240)}")
    }

    suspend fun write(context: Context, site: String, purpose: RecipePurpose, previous: Recipe?, error: String?, inputs: Map<String, String>): RecipeDraft {
        consentProblem(context)?.let { return RecipeDraft(null, it) }
        val skeleton = RecipeWebClient.inspect(context, site, startUrl(site, purpose, inputs))
            ?: return RecipeDraft(null, "Lumo couldn't read ${site.removePrefix("https://")} to write the recipe.")
        val guarded = SemanticPrivacyGuard.forRequest(context).inspectStructure(skeleton).cloudAllow()
            ?: return RecipeDraft(null, "The page's structure didn't pass Lumo's privacy check, so nothing was sent.")
        val settings = SettingsStore.read(context)
        val origin = usageOrigin()
        val route = (if (origin == UsageOrigin.USER) AiRouter.route(AiProviderKind.OPENROUTER, settings) else AiRouter.automaticRoute(settings))
            ?: return RecipeDraft(null, "No cloud model is set up.")
        gate(SettingsStore.cloudConsent(context), route.provider.kind, true)?.let { return RecipeDraft(null, it) }
        val sources = setOf(CloudSource.WEB_RECIPES)
        val text = withTimeoutOrNull(90_000L) {
            val out = StringBuilder()
            var done = false
            route.provider.stream(AiRequest(route.model, instructions(site, purpose, previous, error), listOf(AiMessage.User(guarded)), sources = sources, json = true, thinking = route.thinking,
                tag = UsageTag(UsageFeature.RECIPES, origin))).collect { delta ->
                when (delta) {
                    is AiDelta.Text -> if (out.length < 16_000) out.append(delta.text.take(16_000 - out.length))
                    is AiDelta.Done -> done = true
                    else -> Unit
                }
            }
            out.toString().takeIf { done && it.isNotBlank() }
        }
        return RecipeDraft(text, if (text == null) "The model didn't answer." else "")
    }
}

/**
 * The one tool Home, Ask and cards use for web tasks: runs [purpose] on [site] in the background (one at a time per
 * recipe) and reports the outcome. No model call unless the recipe is missing or broken.
 */
internal object RecipeRunner {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val inFlight = ConcurrentHashMap.newKeySet<String>()

    fun book(context: Context): RecipeBook = RecipeStore(context.applicationContext)

    fun engine(context: Context): RecipeEngine {
        val app = context.applicationContext
        return RecipeEngine(RecipeStore(app), { r, i -> RecipeWebClient.run(app, r, i) }, { s, p, prev, err, i -> RecipeAuthor.write(app, s, p, prev, err, i) })
    }

    fun running(site: String, purpose: RecipePurpose) = Recipes.id(site, purpose.id) in inFlight

    /** Starts a run unless this recipe is already running; [done] gets the outcome on an IO thread. */
    fun request(context: Context, site: String, purpose: RecipePurpose, inputs: Map<String, String>, allowRepair: Boolean = true, done: (RecipeOutcome) -> Unit): Boolean {
        val id = Recipes.id(site, purpose.id)
        if (!inFlight.add(id)) return false
        scope.launch {
            val outcome = try { engine(context).run(site, purpose, inputs, allowRepair) } catch (c: CancellationException) { throw c }
                catch (e: Exception) { LumoLog.record(LogEvent.WEB_SYNC_FAILED, failure = e); RecipeOutcome.Unavailable("The recipe crashed.") }
            finally { inFlight.remove(id) }
            done(outcome)
        }
        return true
    }

    /** Suspending form for Ask's tools. */
    suspend fun run(context: Context, site: String, purpose: RecipePurpose, inputs: Map<String, String>): RecipeOutcome = engine(context).run(site, purpose, inputs)
}
