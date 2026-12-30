# R8 for both build types: shrinking and optimizing the Kotlin and Compose
# code (unshrunk, the debug APK carried 28 MB of dex; interpreted, it made the
# library stutter on fast scrolls).

# JNI: native methods are found by their class's and their own names
# (Java_com_rfandango_haku_1x_NativeCoreActivity_nativeSetPad, ...); the
# classes that hold them stay whole, unmerged and unrenamed.
-keepclasseswithmembers,includedescriptorclasses class * {
    native <methods>;
}

# SDL's C code calls its Java side by name (static methods, fields, the
# activity's overridable methods).
-keep class org.libsdl.app.** { *; }
-keep class * extends org.libsdl.app.SDLActivity { *; }

# SMBJ uses MBassador's annotated handlers with no expression filters.
-keepattributes RuntimeVisibleAnnotations,AnnotationDefault
-keepclassmembers class com.hierynomus.** {
    @net.engio.mbassy.listener.Handler <methods>;
}
# SubscriptionFactory instantiates the default handler by its exact constructor.
-keepclassmembers class net.engio.mbassy.dispatch.ReflectiveHandlerInvocation {
    public <init>(net.engio.mbassy.subscription.SubscriptionContext);
}
-dontwarn javax.el.**
# Only NTLM and guest authentication are configured for Android.
-dontwarn org.ietf.jgss.**

# ONNX Runtime constructs tensors, metadata and exceptions through JNI.
-keep class ai.onnxruntime.** { *; }
