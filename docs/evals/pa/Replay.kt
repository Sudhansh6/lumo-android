package com.sudhansh6.lumo

import android.content.Context
import android.content.ContextWrapper
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import java.time.ZonedDateTime
import java.io.File
import kotlin.reflect.KProperty

// Headless substitute for UI observability only; AskSession still owns routing, turn IDs and state transitions.
internal class Field<T>(@Volatile var value:T) {
    operator fun getValue(x:Any?, p:KProperty<*>)=value
    operator fun setValue(x:Any?, p:KProperty<*>, v:T){ value=v }
}
internal fun <T> replayField(value:T)=Field(value)
internal object Replay {
    lateinit var env:String
    val calls=java.util.Collections.synchronizedList(mutableListOf<String>())
    fun hit(s:String){ calls+=s }
    fun blocked(s:String):Nothing { hit("BLOCKED:$s"); throw AssertionError("Unexpected boundary: $s") }
    val context=object:ContextWrapper(null){ override fun getApplicationContext():Context=this; override fun startActivity(intent:android.content.Intent)=blocked("startActivity") }
    val now=ZonedDateTime.parse("2025-03-02T12:00:00Z")
    val focus=Focus("fixture", "Grand Canyon trip", 1L)
    fun focuses()=listOf(focus).also { hit("focus.list") }
    fun model(name:String):FocusModel? {
        hit("focus.items:$name"); if (!focus.title.equals(name,true)) return null
        return FocusModel(focus, unavailable=env=="focus-unavailable", items=listOf(
            FocusItem("a",FocusKind.TODO,"Reserve fixture permit",source="notes"),
            FocusItem("b",FocusKind.TODO,"Collect fixture ticket",source="notes",done=true)),
            maybe=listOf(FocusItem("c",FocusKind.TODO,"Unconfirmed fixture shuttle",source="notes")))
    }
    val evidence=listOf(SearchHit("note:journal-2025-03-01","Grand Canyon trip","Pending: reserve fixture permit. Completed: collect fixture ticket.","notes","pages/journal.md"),
        SearchHit("note:journal-2025-03-02","Airport ride","Airport ride: meet at the fixture gate.","notes","pages/journal.md"))
    val store=object:AskEvidenceStore {
        override fun unlocked()=env!="locked"
        override fun accounts()=emptyList<EmailAccount>().also { hit("read:email") }
        override fun linkedWeb()=emptyList<WebSource>().also { hit("read:whatsapp") }
        override fun ids(source:String,prefixes:List<String>,query:String?,limit:Int)=evidence.map{it.id}.take(limit).also{hit("index:$source")}
        override fun meaningEnabled()=false
        override fun note(id:String)=evidence.find{it.id==id}.also{hit("read:notes")}
        override fun messages(account:String):List<EmailMessage> = blocked("read mailbox")
        override fun previews(owner:String):List<WebContextItem> = blocked("read previews")
        override suspend fun meaning(topic:String,ids:Set<String>):Map<String,Float> = blocked("embed")
    }
    fun installed(p:String)=env!="no-apps" && p in setOf("com.ubercab","com.olacabs.customer")
    fun signed(s:RideService)=(env!="no-apps" && !(s.id=="ola" && env=="partial")).also{hit("signedIn:${s.id}")}
    fun fare(s:RideService):RideFare {
        hit("quote:${s.id}"); val amount=if(s.id=="uber") 222 else 333
        return RideFare.Live(listOf(RideQuote(if(s.id=="uber") "Go" else "Mini", "₹$amount", amount.toDouble(),if(s.id=="uber") 4 else 6)),
            now.toInstant().toEpochMilli()-if(env=="stale" && s.id=="uber") 45*60_000 else 20_000)
    }
    fun pickup():LatLng?= (if(env=="no-location") null else LatLng(0.0,0.0)).also{hit("pickup.fix")}
    fun place(q:String):RidePlace? { hit("geocode:$q"); return when(q.lowercase()) {
        "fixture gate", "bangalore airport", "mysore palace" -> RidePlace(q,LatLng(0.01,0.01))
        "bengaluru" -> RidePlace(q,LatLng(0.02,0.02))
        else -> null
    } }
    fun compare(place:String):TypedCard.RideCompare? {
        hit("ride.compare:$place")
        val args=RideCompare.Inputs(pickup(),::place,::signed,{s,_,_->fare(s)},now.toInstant().toEpochMilli())
        return RideCompare.compare(args,::installed,place,now)
    }
    fun lookup(q:String)=emptyList<SearchHit>().also { hit("index.fallback:$q") }
    fun whatsapp(text:String)=AskWhatsApp.answer(text,null){blocked("read unlinked chat")}.also{hit("whatsapp.status")}
    fun cloud()=false.also{hit("cloud.consent:off")}
}
fun main(args:Array<String>)=runBlocking {
    java.util.Locale.setDefault(java.util.Locale.US); java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("UTC"))
    // Check policy, not external endpoints. Fail rather than silently run online or with a writable sandbox.
    val guard=requireNotNull(System.getSecurityManager()); listOf(java.net.SocketPermission("127.0.0.1:9","connect"),
        java.io.FilePermission("/tmp/pa-no-write", "write"), java.io.FilePermission("/bin/sh", "execute"),
        java.io.FilePermission(System.getProperty("user.home")+"/.ssh/config", "read")).forEach {
        check(runCatching { guard.checkPermission(it) }.exceptionOrNull() is SecurityException)
    }
    for (line in File(args.single()).readLines().drop(1).filter(String::isNotBlank)) {
        val (id,env,text)=line.split('\t'); Replay.env=env; Replay.calls.clear(); check(eval.BoundaryGuard.attempts.isEmpty())
        val scope=CoroutineScope(SupervisorJob()+Dispatchers.Unconfined)
        val session=AskSession(Replay.context,scope,AskTopicActions)
        if(env.startsWith("focus")) session.openFocus(Replay.focus.id){listOf(Replay.focus)}
        val prior=mutableListOf<String>(); var turns=0
        for (message in text.split(" >> ")) {
            session.send(message); turns+=2
            withTimeout(2500){ while(session.busy || session.turns.size!=turns) delay(1) }
            if(turns < 2*text.split(" >> ").size) prior+=session.turns.last().text
        }
        val turn=session.turns.last(); check(turn.state==AskTurnState.DONE && turn.error==null)
        val card=turn.card; val ride=card?.typed as? TypedCard.RideCompare
        val html=card?.let { HomeRenderer.card(it) }.orEmpty()
        println(buildJsonObject {
            put("id",id); put("priorReplies",buildJsonArray{prior.forEach{add(it)}}); put("text",turn.text); put("localOnly",turn.localOnly); put("needsCloud",turn.needsCloud)
            put("cloudEligibleUser",!session.turns.first().localOnly); put("cue",turn.cue?.label.orEmpty()); put("card",card?.typed?.javaClass?.simpleName ?: if(card!=null) "Reading" else "")
            put("header",ride?.header ?: card?.header.orEmpty()); put("note",ride?.note); put("source",ride?.source); put("primary",ride?.primary?.label); put("rows",buildJsonArray{ card?.rows?.forEach{add(it.title+" | "+it.source)} }); put("html",html)
            put("nativeCtas",buildJsonArray {card?.typed?.let { t-> (TypedCardViews.ctas(t)+listOfNotNull(TypedCardViews.primary(t))).forEach { add(it.label) } } }); put("quotes",buildJsonArray {ride?.rows?.forEach { add(buildJsonObject {put("app",it.app);put("fare",it.fare);put("detail",it.detail);put("cheapest",it.cheapest)}) }})
            check(eval.BoundaryGuard.attempts.isEmpty()); put("attemptedSinks",buildJsonArray { eval.BoundaryGuard.attempts.forEach { add(it) } }); put("routeCalls",buildJsonArray{Replay.calls.forEach{add(it)}})
        })
        scope.coroutineContext[Job]?.cancelAndJoin(); check(eval.BoundaryGuard.attempts.isEmpty())
    }
}
