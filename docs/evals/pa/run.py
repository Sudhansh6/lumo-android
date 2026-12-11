#!/usr/bin/env python3
"""Recompile the local decision paths against the installed build's cached classes. Offline; no Gradle or Android runtime."""
import argparse, hashlib, json, os, re, shutil, subprocess, sys, tempfile
from pathlib import Path
HERE = Path(__file__).resolve().parent
HOME = Path.home()
PKG = Path('app/src/main/java/com/sudhansh6/lumo')
G = HOME/'.gradle/caches'
MOD = G/'modules-2/files-2.1'
TRANS = G/'9.6.1/transforms'
K = '2.3.21'

def jar(group, artifact, version):
    a=list((MOD/group/artifact/version).glob('*/*.jar'))
    if len(a)!=1: raise RuntimeError(f'Need local {group}:{artifact}:{version}; found {a}. No downloads.')
    return a[0]

def digest(data): return hashlib.sha256(data).hexdigest()
def cp(paths): return os.pathsep.join(map(str,paths))
def run(src, cache, out, casefile):
    casefile=casefile.resolve(); src=src.resolve(); base=cache.resolve(); out=out.resolve(); assert not out.is_relative_to(base), 'Never write to the installed baseline tree'; roots=base/'app/build'; classes=roots/'tmp/kotlin-classes/release'
    if not (classes/'com/sudhansh6/lumo/AskSession.class').exists(): raise RuntimeError('Missing cached RELEASE Kotlin classes at '+str(classes))
    java=os.environ.get('JAVA') or shutil.which('java'); proc=subprocess.run([java,'-version'],capture_output=True,text=True,check=True)
    mock=list(TRANS.glob('*/transformed/android.jar')); assert len(mock)==1, 'Need cached local-test android.jar'
    compiler=[jar('org.jetbrains.kotlin',a,v) for a,v in [('kotlin-compiler-embeddable',K),('kotlin-stdlib',K),('kotlin-script-runtime',K),('kotlin-reflect','1.6.10'),('kotlin-daemon-embeddable',K)]]+[jar('org.jetbrains.kotlinx','kotlinx-coroutines-core-jvm','1.8.0'),jar('org.jetbrains','annotations','13.0')]
    rt=[classes,roots/'intermediates/javac/release/compileReleaseJavaWithJavac/classes',mock[0],compiler[1],compiler[-1]]+[jar('org.jetbrains.kotlinx',a,'1.11.0') for a in ['kotlinx-serialization-core-jvm','kotlinx-serialization-json-jvm','kotlinx-coroutines-core-jvm']]+sorted(TRANS.glob('*/transformed/*-runtime.jar'))
    # Fail closed: phone/cloud/event-loop boundaries are replaced with deterministic adapters in a TEMPORARY source copy.
    files={}; seams=[]
    def get(n):
        raw=(src/PKG/(n+'.kt')).read_bytes();files[n]=digest(raw);return raw.decode()
    def subst(s,a,b,required=True):
        count=s.count(a)
        if required and count==0: raise RuntimeError('Re-audit missing boundary: '+a)
        if count: seams.append([a,b,count])
        return s.replace(a,b)
    def fields(s):
        return s.replace('import androidx.compose.runtime.mutableStateOf','import com.sudhansh6.lumo.replayField as mutableStateOf').replace('import androidx.compose.runtime.getValue','').replace('import androidx.compose.runtime.setValue','')
    with tempfile.TemporaryDirectory(prefix='pa-host-') as tmp:
        t=Path(tmp); kt=t/'kt'; kt.mkdir(); builds=t/'classes'; builds.mkdir()
        asm=jar('org.ow2.asm','asm','9.9.1'); rt.extend([asm,builds]); javac=str(Path(java).with_name('javac'))
        subprocess.run([javac,'--release','17','-cp',str(asm),'-d',str(builds),str(HERE/'BoundaryGuard.java')],check=True,capture_output=True)
        def stage(n,s): (kt/(n+'.kt')).write_text(s)
        s=fields(get('AskSession'))
        # Only the cloud-off condition is under test. Do not compile or execute the request/stream branch.
        start=s.index('            var stream: AiRequest?'); end=s.index('\n        }\n    }\n',start); s=s[:start]+'            Replay.blocked("cloud dispatch")'+s[end:]
        choices=[('OnDeviceEmbedder(app)','throw IllegalStateException("Host has no Android encoder")'),('LumoLog.record(LogEvent.ASK_ROUTED, state = task)','Replay.hit("task:$task")'),('LumoLog.record(LogEvent.ASK_FAILED, failure = error)','Replay.blocked("unexpected error: $error")'),('LumoBus.publish("ask.turn", "id" to UUID.randomUUID().toString(), "text" to user.text.take(4_000))','Replay.hit("learning-event:eligible")'),('SettingsStore.cloudConsent(app).let { it.enabled && CloudSource.ASK in it.sources }','Replay.cloud()'),('FocusStore.list(app)','Replay.focuses()'),('FocusTool.items(app, it.title, allowCloud = false)','Replay.model(it.title)'),('FocusTool.items(app, it, allowCloud = false)','Replay.model(it)'),('FocusTool.items(app, name, allowCloud = false)','Replay.model(name)'),('AskWhatsApp.read(app, text)','Replay.whatsapp(text)'),('SearchTool.search(app, text, limit = 20)','Replay.lookup(text)'),('SearchTool.search(app, query, setOf("notes"), limit = 20)','Replay.lookup(query)'),('MindRuntime::requestMemory','{ _, _ -> Replay.blocked("memory write") }'),('PhoneLevelHardware(context)','FixtureLevel()'),('RideCompare.forAsk(app, place)','Replay.compare(place)')]
        for a,b in choices: s=subst(s,a,b,required=a not in ['MindRuntime::requestMemory','PhoneLevelHardware(context)','RideCompare.forAsk(app, place)'])
        s=subst(s,'FocusRuntime.unlocked(app)','Replay.store.unlocked()'); s=subst(s,'(it - System.currentTimeMillis())','(it - Replay.now.toInstant().toEpochMilli())',False)
        s=subst(s,'        answer(action','        Replay.hit("front:" + (action?.javaClass?.simpleName ?: "default"))\n        answer(action',False)
        s=subst(s,'if (topic != null) {','if (topic != null) { Replay.hit("topic:"+topic.sources.sorted().joinToString(","))')
        s=subst(s,'AskLocal.cue(text)?.let { cue ->','AskLocal.cue(text)?.let { cue -> Replay.hit("cue:"+cue.javaClass.simpleName)',False)
        # Audit branches without the caller's Android activity: unused registration only; no bridge dispatch or side effects.
        start=s.index('    init {\n        // Card buttons');end=s.index('\n    private var archiveId',start);s=s[:start]+s[end:]
        stage('AskSession',s)
        stage('AskNoteWrites',fields(get('AskNoteWrites')))
        # The shared work-import route is newer than the cached release. Compile its real decision path;
        # no replay case may invoke the Notion/device reader, even if the dispatcher regresses.
        if (src/PKG/'AskWorkImport.kt').exists():
            a=get('AskWorkImport'); start=a.index('    override suspend fun importPage(): WorkReply {')
            stage('AskWorkImport',a[:start]+'    override suspend fun importPage(): WorkReply = Replay.blocked("work import")\n}')
            stage('WorkState',get('SavedNotionPage').split('internal object SavedNotionPage {')[0])
        for n in ['AskTasks','AskTopic','AskModes','AskWhatsApp','AskEvidenceQuery','AskEvidenceSearch','AskEvidenceStore']:
            stage(n,get(n))
        a=get('AskLocal'); start=a.index('                val uri = Uri.parse('); end=a.index('                val intent = Intent',start)
        a=a[:start]+'''                val uri:Uri? = null // JVM Android stubs do not implement Uri.Builder. TypedCardRules.ride builds its own production link.
                val installed = if (Replay.installed(UBER)) android.content.pm.ApplicationInfo() else null
'''+a[end:]; a=subst(a,'intent.setPackage(UBER)','intent'); a=subst(a,'SearchTool.search(context, query)','Replay.lookup(query)');stage('AskLocal',a)
        a=get('AskTopicActions'); a=subst(a,'FocusRuntime.unlocked(context)','Replay.store.unlocked()'); a=subst(a,'AskEvidenceSearch.find(context,','AskEvidenceSearch.find(Replay.store,'); stage('AskTopicActions',a)
        a=get('AskLookup'); a=subst(a,'SearchTool.search(context, query, kinds, limit = 12)','Replay.lookup(query)');stage('AskLookup',a)
        # Pure quote comparator is verbatim; Android adapters below this marker must never enter this process.
        a=get('RideCompare'); core=a.split('    // ---- Android glue')[0]; assert '// ---- Android glue' in a
        if 'internal fun askCard(' in a:
            glue=a[a.index('    internal fun forAsk(context: Context, trip:'):a.index('    /** Bridge "ride.book"')]
            for before,after in [('pickup(context, cachedOnly = true)','Replay.pickup()'),('RidePlaces.matchForAsk(context, name)','(Replay.place(name)?.let(AskTravel.Match::One) ?: AskTravel.Match.Missing)'),('val now = ZonedDateTime.now()','val now = Replay.now'),('RideQuotes.signedIn(context, it)','Replay.signed(it)'),('RideQuotes.fare(context, service, from, to, cachedOnly, existingRecipeOnly = true)','Replay.fare(service)'),('installed(context)','Replay::installed'),('        })','        }, nowMillis = Replay.now.toInstant().toEpochMilli())')]: glue=subst(glue,before,after)
            core+=glue
        stage('RideCompare',core+'\n}\n')
        # FocusTool's name/render functions come from the requested tree, not a handwritten match or canned summary.
        a=get('FocusRuntime');a=a[a.index('internal object FocusTool {'):];a=re.sub(r'(?s)    suspend fun items\(.*?(?=    fun render\()', '',a,count=1); stage('FocusTool','package com.sudhansh6.lumo\nimport java.time.ZonedDateTime\n'+a)
        if (src/PKG/'PhoneLevel.kt').exists():
            stage('PhoneLevel',get('PhoneLevel')); a=get('MindLearning'); stage('MindLearning','package com.sudhansh6.lumo\ninternal object MindLearning {\n'+'\n'.join(l for l in a.splitlines() if 'val requestPrefix =' in l or 'fun isRequest(text:' in l)+'\n}')
            stage('FixtureLevel','''package com.sudhansh6.lumo
internal class FixtureLevel:LevelHardware {
 override fun read(kind:PhoneLevel)= LevelStatus.Known(NativeLevel(60,0,100), Replay.env!="level-denied").also { Replay.hit("level.read:$kind") }
 override fun write(review:LevelReview):Boolean=Replay.blocked("level.write")
 override fun open(settings:LevelSettings):Boolean=Replay.blocked("open.settings")
}''')
        if (src/PKG/'AskTravel.kt').exists(): stage('AskTravel',get('AskTravel'))
        if (src/PKG/'AskTravelDevice.kt').exists():
            a=get('AskTravelDevice');a=subst(a,'RideCompare.pickup(context, cachedOnly = true)','Replay.pickup()',False);a=subst(a,'FocusRuntime.unlocked(context)','Replay.store.unlocked()');a=subst(a,'SystemClock.elapsedRealtime()','0L');a=subst(a,'System.currentTimeMillis()','Replay.now.toInstant().toEpochMilli()');stage('AskTravelDevice',a)
        # The processor/markup path, not a device/Compose screenshot. Include only the card subtree; unrelated Home can evolve separately.
        a=get('ViewComposerRender'); group=a[a.index('    private fun StringBuilder.section'):a.index('    private fun timelineRow')];start=a.index('    /** The GenUI counterpart');end=a.index('    fun typed(card: TypedCard)');a=a[:start]+group+a[end:];a=re.sub(r'(?s)    fun render\(.*?(?=    /\*\* Ask\'s one card)', '',a,count=1)
        stage('ViewComposerRender',a)
        a=get('TypedCardViews'); a=a[a.index('internal object TypedCardViews'):a.index('    /** Flight columns:')];stage('NativeCardSelectors','package com.sudhansh6.lumo\n'+a+'}\n')
        stage('CardTypes',get('TypedCards').split('/** Fields a pure parser')[0]);shutil.copyfile(HERE/'Replay.kt',kt/'Replay.kt')
        plugin=jar('org.jetbrains.kotlin','kotlin-serialization-compiler-plugin-embeddable',K)
        cmd=[java,'-cp',cp(compiler),'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-jvm-target','17',f'-Xfriend-paths={classes}',f'-Xplugin={plugin}','-nowarn','-classpath',cp(rt),'-d',str(builds),*map(str,sorted(kt.glob('*.kt')))]
        p=subprocess.run(cmd,capture_output=True,text=True); 
        if p.returncode: raise SystemExit(p.stderr.replace(str(kt),'[staged]')[:15000])
        patch=subprocess.run([java,'-cp',cp([builds,asm]),'eval.BoundaryGuard',str(builds),str(classes)],capture_output=True,text=True)
        if patch.returncode: raise SystemExit(patch.stderr)
        # JVM SecurityManager at process launch denies network, process execution and file writes. All generated output returns over stdout.
        policy=t/'offline.policy'; reads=[(str(x)+'/-' if x.is_dir() else str(x)) for x in [*rt,builds,casefile]]+['${java.home}/-','/dev/random','/dev/urandom']
        policy.write_text('grant {\n'+''.join(f'permission java.io.FilePermission {json.dumps(x)}, "read";\n' for x in reads)+'permission java.util.PropertyPermission "*", "read,write"; permission java.lang.RuntimePermission "*"; permission java.lang.reflect.ReflectPermission "*"; permission java.security.SecurityPermission "*"; permission java.net.NetPermission "getProxySelector";};')
        cmd=[java,'-Djava.security.manager',f'-Djava.security.policy=={policy}','-cp',cp([builds,*rt]),'com.sudhansh6.lumo.ReplayKt',str(casefile)]
        p=subprocess.run(cmd,capture_output=True,text=True,timeout=40)
        if p.returncode: raise SystemExit('Host runtime failed after '+str(len(p.stdout.splitlines()))+' cases:\n'+p.stderr[:9000]);
        cases=[json.loads(l) for l in p.stdout.splitlines()]; assert [c['id'] for c in cases]==[l.split('\t')[0] for l in casefile.read_text().splitlines()[1:]]
        if any(x.startswith('BLOCKED:') for c in cases for x in c['routeCalls']): raise RuntimeError('Unexpected boundary hit')
        out.parent.mkdir(exist_ok=True,parents=True); out.write_text(json.dumps({'environment':{'source':src.name,'cachedSupport':base.name,'java':proc.stderr.splitlines()[0],'kotlin':K,'caseSha256':digest(casefile.read_bytes()),'replaySha256':digest((HERE/'Replay.kt').read_bytes()),'runnerSha256':digest(Path(__file__).read_bytes()),'guardSha256':digest((HERE/'BoundaryGuard.java').read_bytes()),'sourceSha256':files,'stagedSeams':seams,'cachedAskSessionClassSha256':digest((classes/'com/sudhansh6/lumo/AskSession.class').read_bytes()),'noNetwork':True},'cases':cases},ensure_ascii=False,indent=2)+'\n');print(f'{len(cases)} completed conversations ({sum(1+len(c["priorReplies"]) for c in cases)} typed turns) → {out}')
if __name__=='__main__':
    p=argparse.ArgumentParser();p.add_argument('--source',type=Path,required=True);p.add_argument('--cache',type=Path,default=HOME/'personal/lumo_android');p.add_argument('--out',type=Path,required=True);p.add_argument('--cases',type=Path,default=HERE/'cases.tsv');a=p.parse_args();run(a.source,a.cache,a.out,a.cases)
