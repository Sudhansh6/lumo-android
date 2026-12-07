-keepattributes *Annotation*, InnerClasses
-keep @kotlinx.serialization.Serializable class com.sudhansh6.lumo.** { *; }
-keep,includedescriptorclasses class com.sudhansh6.lumo.**$$serializer { *; }

# Quiet library diagnostics in release; LumoLog uses Log.println for typed metadata.
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
    public static int i(...);
}
-keeppackagenames com.sudhansh6.lumo,com.sudhansh6.lumo.**

# LiteRT-LM uses named JNI methods and Kotlin result holders from the native library.
-keep class com.google.ai.edge.litertlm.** { *; }

# MediaPipe's packaged annotation-processor metadata references compile-time JDK model APIs.
-dontwarn javax.annotation.processing.AbstractProcessor
-dontwarn javax.annotation.processing.SupportedAnnotationTypes
-dontwarn javax.lang.model.SourceVersion
-dontwarn javax.lang.model.element.Element
-dontwarn javax.lang.model.element.ElementKind
-dontwarn javax.lang.model.element.Modifier
-dontwarn javax.lang.model.type.TypeMirror
-dontwarn javax.lang.model.type.TypeVisitor
-dontwarn javax.lang.model.util.SimpleTypeVisitor8
