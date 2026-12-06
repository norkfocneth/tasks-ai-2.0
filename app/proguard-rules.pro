-keep class com.k2fsa.sherpa.onnx.** { *; }
-dontwarn com.k2fsa.sherpa.onnx.**
-keep class dev.taskai.SherpaTtsSliceCallback { *; }
-keep interface dev.taskai.SherpaTtsSliceCallback$SliceForwarder { *; }
-keepclassmembers class * implements kotlin.jvm.functions.Function1 {
    public java.lang.Integer invoke(float[]);
    public java.lang.Object invoke(java.lang.Object);
}
-keep class dev.ffmpegkit.whisper.** { *; }
-dontwarn dev.ffmpegkit.whisper.**
-keep class dev.taskai.LlamaBridge** { *; }
-keep interface dev.taskai.LlamaBridge$StreamCallback { *; }
-keepclassmembers class * implements dev.taskai.LlamaBridge$StreamCallback {
    public boolean onChunk(java.lang.String);
}
-keepattributes JavascriptInterface
-keep class dev.taskai.TaskAiBridge { *; }
-keepclassmembers class dev.taskai.TaskAiBridge {
    @android.webkit.JavascriptInterface <methods>;
}
-keep interface dev.taskai.BridgeHostCallbacks { *; }
-keep class dev.taskai.TaskWebBridge { *; }
-dontwarn org.tukaani.xz.**
-dontwarn com.github.luben.zstd.**
-dontwarn org.brotli.dec.**
-dontwarn org.apache.commons.compress.compressors.lz4.**
-dontwarn org.apache.commons.compress.compressors.snappy.**
-dontwarn org.apache.commons.compress.compressors.pack200.**
-dontwarn org.apache.commons.compress.archivers.sevenz.**
-dontwarn org.objectweb.asm.**
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
-dontwarn javax.annotation.**
