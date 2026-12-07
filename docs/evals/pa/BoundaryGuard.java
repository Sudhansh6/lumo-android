package eval;

import java.nio.file.*;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import org.objectweb.asm.*;

/** Mark even an attempted handoff, not just an observed side effect. Patched class copies live only in tmp. */
public final class BoundaryGuard {
    public static final List<String> attempts = new CopyOnWriteArrayList<>();
    public static void reject(String which) { attempts.add(which); throw new AssertionError("Unexpected sink: " + which); }
    public static void main(String[] args) throws Exception {
        Path built=Path.of(args[0]), cache=Path.of(args[1]);
        var targets=Map.of("CardActions",Set.of("run","perform","open","launch"), "MomentActions",Set.of("open"),
            "LumoNotificationListener$Companion",Set.of("reply"), "ConnectorScheduler",Set.of("syncNow"),
            "RecipeRunner",Set.of("request"), "AskLocal",Set.of("open"));
        for(var entry:targets.entrySet()) {
            String owner=entry.getKey(); Path suffix=Path.of("com/sudhansh6/lumo",owner+".class");
            Path target=built.resolve(suffix), orig=Files.exists(target)?target:cache.resolve(suffix);
            ClassReader r=new ClassReader(Files.readAllBytes(orig)); ClassWriter w=new ClassWriter(r,ClassWriter.COMPUTE_MAXS);
            var patched=new HashSet<String>();
            r.accept(new ClassVisitor(Opcodes.ASM9,w){
                public MethodVisitor visitMethod(int flags,String name,String desc,String sig,String[] exceptions){
                    MethodVisitor next=super.visitMethod(flags,name,desc,sig,exceptions);
                    String base=name.split("\\$",2)[0];
                    if(!entry.getValue().contains(base)) return next;
                    patched.add(base);
                    return new MethodVisitor(Opcodes.ASM9,next){public void visitCode(){super.visitCode();super.visitLdcInsn(owner+"."+base);
                        super.visitMethodInsn(Opcodes.INVOKESTATIC,"eval/BoundaryGuard","reject","(Ljava/lang/String;)V",false);}};
                }
            },0);
            if(!patched.equals(entry.getValue())) throw new AssertionError(owner+": missing guard(s): "+patched);
            Files.createDirectories(target.getParent());Files.write(target,w.toByteArray());
        }
    }
}
