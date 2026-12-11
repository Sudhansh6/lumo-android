package com.sudhansh6.lumo

import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ResultReceiver
import android.os.SystemClock
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.core.app.ServiceCompat
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.io.ByteArrayInputStream
import java.net.URI
import java.util.Collections

/**
 * :connector_web side of Lumo recipes. RUN executes a saved recipe in a hidden WebView with the user's own Lumo web
 * session; INSPECT opens a signed-in page once and returns its structure-only skeleton (RecipeSkeleton, built here so
 * raw page data never leaves this process). Both stay on the recipe's site: other origins can't be navigated to,
 * nothing but GET leaves for another origin, and booking/payment requests are refused (RecipeGuard.allowsRequest).
 */
class ConnectorRecipeService : Service() {
    private var session: RecipeWebSession? = null
    private var receiver: ResultReceiver? = null
    private var acquired = false
    private var startId = 0

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        this.startId = startId
        val incoming: ResultReceiver? = if (Build.VERSION.SDK_INT >= 33) intent?.getParcelableExtra(EXTRA_RECEIVER, ResultReceiver::class.java)
        else @Suppress("DEPRECATION") intent?.getParcelableExtra(EXTRA_RECEIVER)
        if (receiver != null) {
            incoming?.send(1, result(KIND_BUSY, "Lumo's web reader is busy."))
            return START_NOT_STICKY // Never replace another trip's receiver or terminate its reader.
        }
        receiver = incoming
        startForeground(ConnectorNotification.NOTIFICATION_ID, ConnectorNotification.notification(this))
        if (!ConnectorWebProfile.ready || !ConnectorWebSessionLock.acquire()) {
            finish(result(KIND_BUSY, "Lumo's web reader is busy."))
            return START_NOT_STICKY
        }
        acquired = true
        ConnectorWebProfile.applyForgets(this)
        val site = intent?.getStringExtra(EXTRA_SITE).orEmpty()
        when (intent?.getStringExtra(EXTRA_MODE)) {
            MODE_RUN -> {
                val recipe = intent.getStringExtra(EXTRA_RECIPE)?.let(Recipes::decode)
                val inputs = intent.getStringExtra(EXTRA_INPUTS)?.let { text ->
                    runCatching { Json.parseToJsonElement(text).jsonObject.mapValues { (it.value as JsonPrimitive).content } }.getOrNull()
                }.orEmpty()
                if (recipe == null || RecipeGuard.problems(recipe).isNotEmpty()) finish(result(KIND_BROKEN, "The recipe failed Lumo's safety check."))
                else session = RecipeWebSession(this, recipe.site, ::finish).also { it.run(recipe, inputs) }
            }
            MODE_INSPECT -> {
                val url = intent.getStringExtra(EXTRA_URL)?.takeIf { Recipes.origin(site) != null }?.let { Recipes.resolve(site, it) }
                if (url == null) finish(result(KIND_BROKEN, "Lumo doesn't read this site."))
                else session = RecipeWebSession(this, site, ::finish).also { it.inspect(url) }
            }
            else -> finish(result(KIND_BROKEN, "Unknown recipe request."))
        }
        return START_NOT_STICKY
    }

    private fun finish(bundle: Bundle) {
        receiver?.send(1, bundle)
        receiver = null
        session?.close()
        session = null
        if (acquired) { acquired = false; ConnectorWebSessionLock.release() }
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf(startId)
    }

    override fun onDestroy() {
        if (receiver != null) finish(result(KIND_BUSY, "Lumo stopped the web reader."))
        if (acquired) { acquired = false; ConnectorWebSessionLock.release() }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val EXTRA_MODE = "recipe.mode"
        const val EXTRA_SITE = "recipe.site"
        const val EXTRA_RECIPE = "recipe.json"
        const val EXTRA_INPUTS = "recipe.inputs"
        const val EXTRA_URL = "recipe.url"
        const val EXTRA_RECEIVER = "recipe.receiver"
        const val MODE_RUN = "run"
        const val MODE_INSPECT = "inspect"
        const val RESULT_KIND = "kind"
        const val RESULT_ERROR = "error"
        const val RESULT_OUTPUT = "output"
        const val RESULT_SKELETON = "skeleton"
        const val RESULT_MS = "ms"
        const val KIND_OK = "OK"
        const val KIND_BROKEN = "BROKEN"
        const val KIND_SIGNED_OUT = "SIGNED_OUT"
        const val KIND_BUSY = "BUSY"
        const val KIND_RENDERER_GONE = "RENDERER_GONE"

        fun result(kind: String, error: String = "") = Bundle().apply { putString(RESULT_KIND, kind); putString(RESULT_ERROR, error.take(300)) }
    }
}

/** One hidden page of one site, driven step by step from the recipe's data. */
internal class RecipeWebSession(private val context: Context, private val site: String, private val done: (Bundle) -> Unit) {
    private val recipeHandler = Handler(Looper.getMainLooper())
    private val started = SystemClock.elapsedRealtime()
    private var view: WebView? = null
    private var host: WebViewHost? = null
    private var pageDone: (() -> Unit)? = null
    private var finished = false
    @Volatile private var mainStatus = 0
    @Volatile private var inspecting = false
    @Volatile private var tripRead = false
    private val requested = Collections.synchronizedList(mutableListOf<String>())

    private fun js(value: String) = JsonPrimitive(value).toString()

    private fun create(): WebView {
        val view = WebView(context)
        ConnectorWebRunner.configure(view, context, WebSites.forUrl(context, site))
        view.webViewClient = RecipeClient()
        return view
    }

    /** Recipe pages use our scheduler even when their WebView is detached. */
    private inner class RecipeClient : WebViewClient() {
        override fun onPageFinished(view: WebView, url: String?) {
            if (url == null || Recipes.resolve(site, url) == null) return
            when {
                mainStatus == 401 -> fail(ConnectorRecipeService.KIND_SIGNED_OUT, "${host()} asked to sign in again.")
                mainStatus >= 400 -> fail(ConnectorRecipeService.KIND_BROKEN, "HTTP $mainStatus loading ${RecipeSkeleton.path(site, url) ?: "the page"}")
                else -> pageDone?.let { next -> pageDone = null; recipeHandler.postDelayed(next, SETTLE_MS) }
            }
        }
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            if (Recipes.resolve(site, request.url.toString()) != null) return false
            // The site sent the page elsewhere (its sign-in, most often): stay put and say so.
            if (request.isForMainFrame) recipeHandler.post { fail(ConnectorRecipeService.KIND_SIGNED_OUT, "${host()} asked to sign in again.") }
            return true
        }
        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
            val url = request.url.toString()
            if (tripRead && Recipes.resolve(site, url) == null || !RecipeGuard.allowsRequest(site, request.method, url)) {
                return WebResourceResponse("text/plain", "utf-8", 403, "Blocked by Lumo", emptyMap(), ByteArrayInputStream(ByteArray(0)))
            }
            if (inspecting && !request.isForMainFrame && request.method.equals("GET", true) && Recipes.resolve(site, url) != null && requested.size < 60) requested += url
            return null
        }
        override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
            if (request.isForMainFrame) mainStatus = response.statusCode
        }
        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: android.webkit.WebResourceError) {
            if (request.isForMainFrame) fail(ConnectorRecipeService.KIND_BUSY, WebFailure.load(error.errorCode, error.description?.toString().orEmpty()))
        }
        override fun onRenderProcessGone(view: WebView, detail: android.webkit.RenderProcessGoneDetail): Boolean {
            host?.detach()
            host = null
            this@RecipeWebSession.view = null
            runCatching { view.destroy() }
            fail(ConnectorRecipeService.KIND_RENDERER_GONE, WebFailure.CRASHED)
            return true
        }
    }

    private fun host() = runCatching { URI(site).host.removePrefix("m.").removePrefix("www.") }.getOrDefault("The site")

    private fun open(url: String, then: () -> Unit) {
        val v = view ?: create().also { created ->
            view = created
            host = WebViewHost.attach(context, created, ConnectorWebRunner.viewport(context, WebSites.forUrl(context, site)), WebSites.forUrl(context, site).renderVisible)
        }
        mainStatus = 0
        pageDone = then
        v.loadUrl(url)
    }

    private fun deadline(ms: Long) = recipeHandler.postDelayed({ fail(ConnectorRecipeService.KIND_BUSY, "The site took too long.") }, ms)

    /** Evaluates [script] every [every] ms until [accept] takes its value, or [onTimeout] at [until]. */
    private fun poll(script: String, until: Long, every: Long = 150L, accept: (String) -> Boolean, onTimeout: () -> Unit) {
        if (finished) return
        val v = view ?: return
        v.evaluateJavascript(script) { raw ->
            if (finished) return@evaluateJavascript
            val value = decode(raw)
            if (accept(value)) return@evaluateJavascript
            if (SystemClock.elapsedRealtime() >= until) onTimeout() else recipeHandler.postDelayed({ poll(script, until, every, accept, onTimeout) }, every)
        }
    }

    private fun decode(raw: String?): String = runCatching {
        if (raw == null || raw == "null") "" else (Json.parseToJsonElement(raw) as JsonPrimitive).content
    }.getOrDefault("")

    // ---- RUN ----------------------------------------------------------------------------------

    fun run(recipe: Recipe, inputs: Map<String, String>) {
        // A trip contains a location. Even subresource GETs stay on the authorized ride origin.
        tripRead = recipe.purpose == Recipes.RIDE_QUOTES.id
        deadline(RUN_TIMEOUT_MS)
        val first = recipe.steps.firstOrNull() as? RecipeStep.Load
        val start = runCatching { first?.let { Recipes.fill(it.url, inputs, url = true) } }.getOrNull()?.let { Recipes.resolve(site, it) }
            ?: Recipes.resolve(site, "/robots.txt")!!
        open(start) { step(recipe, inputs, if (first != null) 1 else 0) }
    }

    private fun step(recipe: Recipe, inputs: Map<String, String>, at: Int) {
        if (finished) return
        val step = recipe.steps.getOrNull(at) ?: return extract(recipe, inputs)
        val next = { step(recipe, inputs, at + 1) }
        when (step) {
            is RecipeStep.Load -> {
                val url = runCatching { Recipes.resolve(site, Recipes.fill(step.url, inputs, url = true)) }.getOrNull()
                    ?: return fail(ConnectorRecipeService.KIND_BROKEN, "step $at: bad page address")
                open(url, next)
            }
            is RecipeStep.Wait -> poll("String(!!document.querySelector(${js(step.selector)}))", SystemClock.elapsedRealtime() + step.timeoutMs,
                accept = { (it == "true").also { found -> if (found) next() } },
                onTimeout = { fail(ConnectorRecipeService.KIND_BROKEN, "step $at: the page never showed ${step.selector.take(60)}") })
            is RecipeStep.Fetch -> {
                val filled = runCatching {
                    Triple(Recipes.resolve(site, Recipes.fill(step.url, inputs, url = true)), step.body?.let { Recipes.fill(it, inputs, url = false) },
                        step.headers.mapValues { Recipes.fill(it.value, inputs, url = false) })
                }.getOrNull()
                val url = filled?.first ?: return fail(ConnectorRecipeService.KIND_BROKEN, "step $at: bad endpoint")
                val headers = JsonObject(filled.third.mapValues { JsonPrimitive(it.value) }).toString()
                val body = filled.second?.let(::js) ?: "undefined"
                view?.evaluateJavascript("""(function(){var s=window.__lumoRecipe=window.__lumoRecipe||{responses:{}};s.state='';
                    fetch(${js(url)},{method:${js(step.method)},headers:$headers,body:$body,credentials:'include'})
                    .then(function(r){return r.text().then(function(t){s.responses[${js(step.saveAs)}]={status:r.status,body:t.slice(0,400000)};s.state='done:'+r.status;});})
                    .catch(function(e){s.state='error:'+String(e).slice(0,120);});})()""", null)
                poll("String((window.__lumoRecipe||{}).state||'')", SystemClock.elapsedRealtime() + FETCH_TIMEOUT_MS, accept = { state ->
                    when {
                        state.startsWith("done:") -> {
                            val status = state.removePrefix("done:").toIntOrNull() ?: 0
                            when {
                                status == 401 -> fail(ConnectorRecipeService.KIND_SIGNED_OUT, "${host()} asked to sign in again.")
                                status >= 400 -> fail(ConnectorRecipeService.KIND_BROKEN, "HTTP $status from ${RecipeSkeleton.path(site, url) ?: "the site"}")
                                else -> next()
                            }
                            true
                        }
                        state.startsWith("error:") -> { fail(ConnectorRecipeService.KIND_BROKEN, "step $at: ${state.removePrefix("error:")}"); true }
                        else -> false
                    }
                }, onTimeout = { fail(ConnectorRecipeService.KIND_BUSY, "step $at: the site didn't answer") })
            }
        }
    }

    private fun extract(recipe: Recipe, inputs: Map<String, String>) {
        val input = JsonObject(inputs.mapValues { JsonPrimitive(it.value) }).toString()
        view?.evaluateJavascript("""(function(){try{var out=(function(input,responses){"use strict";
${recipe.extract}
})($input,(window.__lumoRecipe||{responses:{}}).responses);return JSON.stringify({ok:true,out:out===undefined?null:out});}
catch(e){return JSON.stringify({ok:false,error:String(e&&e.message||e).slice(0,160)});}})()""") { raw ->
            if (finished) return@evaluateJavascript
            val result = runCatching { Json.parseToJsonElement(decode(raw)).jsonObject }.getOrNull()
            when {
                result == null -> fail(ConnectorRecipeService.KIND_BROKEN, "extract returned nothing")
                (result["ok"] as? JsonPrimitive)?.booleanOrNull != true -> fail(ConnectorRecipeService.KIND_BROKEN, "extract: " + ((result["error"] as? JsonPrimitive)?.contentOrNull ?: "failed"))
                else -> finish(ConnectorRecipeService.result(ConnectorRecipeService.KIND_OK).apply {
                    putString(ConnectorRecipeService.RESULT_OUTPUT, result["out"].toString().take(60_000))
                })
            }
        }
    }

    // ---- INSPECT ------------------------------------------------------------------------------

    fun inspect(url: String) {
        inspecting = true
        deadline(INSPECT_TIMEOUT_MS)
        open(url) {
            view?.evaluateJavascript(HOOK, null)
            recipeHandler.postDelayed({ collect() }, INSPECT_WAIT_MS)
        }
    }

    private fun collect() {
        val early = synchronized(requested) { requested.distinct().take(20) }
        view?.evaluateJavascript("""(function(){var s=window.__lumoInspect=window.__lumoInspect||{calls:[]};s.ready=false;
            var o=location.origin;var have={};s.calls.forEach(function(c){have[c.url]=1;});
            var urls=performance.getEntriesByType('resource').filter(function(e){return (e.initiatorType==='fetch'||e.initiatorType==='xmlhttprequest')&&e.name.indexOf(o)===0;}).map(function(e){return e.name;});
            urls=urls.concat(${JsonArray(early.map(::JsonPrimitive))}).filter(function(u,i,a){return a.indexOf(u)===i&&!have[u];}).slice(0,6);
            Promise.all(urls.map(function(u){return fetch(u,{credentials:'include'}).then(function(r){return r.text().then(function(t){return {method:'GET',url:u,status:r.status,response:t.slice(0,60000)};});}).catch(function(){return null;});}))
            .then(function(list){s.refetched=list.filter(Boolean);s.ready=true;});})()""", null)
        poll("String(!!(window.__lumoInspect&&window.__lumoInspect.ready))", SystemClock.elapsedRealtime() + 10_000L,
            accept = { (it == "true").also { ready -> if (ready) snapshot() } }, onTimeout = { snapshot() })
    }

    private fun snapshot() {
        view?.evaluateJavascript(DOM) { raw ->
            if (finished) return@evaluateJavascript
            val capture = decode(raw)
            val skeleton = RecipeSkeleton.build(site, capture)
            finish(ConnectorRecipeService.result(ConnectorRecipeService.KIND_OK).apply { putString(ConnectorRecipeService.RESULT_SKELETON, skeleton) })
        }
    }

    // ---- Lifecycle ----------------------------------------------------------------------------

    private fun fail(kind: String, error: String) {
        if (finished) return
        finish(ConnectorRecipeService.result(kind, error))
    }

    private fun finish(bundle: Bundle) {
        if (finished) return
        finished = true
        bundle.putLong(ConnectorRecipeService.RESULT_MS, SystemClock.elapsedRealtime() - started)
        recipeHandler.removeCallbacksAndMessages(null)
        done(bundle)
    }

    fun close() {
        finished = true
        recipeHandler.removeCallbacksAndMessages(null)
        host?.detach()
        view?.let { v -> runCatching { v.stopLoading(); v.destroy() } }
        view = null
        host = null
    }

    companion object {
        private const val SETTLE_MS = 400L
        private const val RUN_TIMEOUT_MS = 30_000L
        private const val FETCH_TIMEOUT_MS = 12_000L
        private const val INSPECT_WAIT_MS = 8_000L
        private const val INSPECT_TIMEOUT_MS = 45_000L

        /** Inspect only: records this site's own fetch/XHR calls (bodies bounded) after the page loads. */
        private val HOOK = """(function(){if(window.__lumoInspect&&window.__lumoInspect.hooked)return;var s=window.__lumoInspect={calls:[],hooked:true};
            function same(u){try{return new URL(u,location.href).origin===location.origin;}catch(e){return false;}}
            function push(c){if(s.calls.length<30)s.calls.push(c);}
            var of=window.fetch;window.fetch=function(input,init){var url=(typeof input==='string')?input:(input&&input.url)||'';
              var method=String((init&&init.method)||(input&&input.method)||'GET').toUpperCase();var body=(init&&typeof init.body==='string')?init.body.slice(0,6000):null;
              var p=of.apply(this,arguments);if(same(url))p.then(function(r){r.clone().text().then(function(t){push({method:method,url:new URL(url,location.href).href,status:r.status,request:body,response:t.slice(0,60000)});}).catch(function(){});}).catch(function(){});return p;};
            var oo=XMLHttpRequest.prototype.open,os=XMLHttpRequest.prototype.send;
            XMLHttpRequest.prototype.open=function(m,u){this.__l={method:String(m).toUpperCase(),url:u};return oo.apply(this,arguments);};
            XMLHttpRequest.prototype.send=function(b){var x=this,l=x.__l;if(l&&same(l.url)){l.request=typeof b==='string'?b.slice(0,6000):null;
              x.addEventListener('loadend',function(){try{push({method:l.method,url:new URL(l.url,location.href).href,status:x.status,request:l.request,response:String(x.responseText||'').slice(0,60000)});}catch(e){}});}
              return os.apply(this,arguments);};
            try{window.dispatchEvent(new PopStateEvent('popstate',{state:history.state}));}catch(e){}})()"""

        /** Inspect only: where price-like text sits (CSS paths, the token, and its row's leaf cells). Redacted in RecipeSkeleton. */
        private val DOM = """(function(){var re=/(₹|Rs\.?\s?|INR\s?|US\$|A\$|C\$|\$|€|£|¥)\s?\d[\d,]*(\.\d{1,2})?(\s?[-–]\s?(₹|Rs\.?\s?|INR\s?|\$|€|£)?\s?\d[\d,]*(\.\d{1,2})?)?/;
            function css(el){var s=el.tagName.toLowerCase();var t=el.getAttribute('data-testid');if(t&&/^[A-Za-z0-9_-]{1,40}$/.test(t))return s+'[data-testid='+t+']';
              if(el.id&&/^[A-Za-z][A-Za-z0-9_-]{0,39}$/.test(el.id))s+='#'+el.id;
              var c=(typeof el.className==='string')?el.className.trim().split(/\s+/).filter(function(x){return /^[A-Za-z_-][A-Za-z0-9_-]{0,39}$/.test(x);}).slice(0,2):[];
              c.forEach(function(x){s+='.'+x;});return s;}
            var out=[];if(document.body){var w=document.createTreeWalker(document.body,NodeFilter.SHOW_TEXT);var n;
            while((n=w.nextNode())&&out.length<12){var m=re.exec(n.nodeValue||'');if(!m)continue;var el=n.parentElement;if(!el)continue;
              var chain=[];var a=el;for(var i=0;i<6&&a&&a!==document.body;i++){chain.unshift(css(a));a=a.parentElement;}
              var row=el;for(var j=0;j<4&&row.parentElement&&row.parentElement!==document.body;j++){row=row.parentElement;if((row.innerText||'').length>12)break;}
              var cells=[];row.querySelectorAll('*').forEach(function(c){if(cells.length<12&&c.children.length===0&&(c.textContent||'').trim())cells.push({path:css(row)+' '+css(c),text:(c.textContent||'').trim().slice(0,80)});});
              out.push({chain:[chain.join(' > ')],token:m[0],row:cells});}}
            var s=window.__lumoInspect||{calls:[]};return JSON.stringify({calls:(s.calls||[]).concat(s.refetched||[]),dom:out});})()"""
    }
}
