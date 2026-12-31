# EasySSH Release ProGuard / R8 Keep Rules

-keepattributes Signature,Exceptions,InnerClasses,EnclosingMethod,AnnotationDefault,*Annotation*

# Keep app data models, crypto DTOs, and Android Auto entrypoints
-keep class in.pranavakshit.easyssh.data.** { *; }
-keep class in.pranavakshit.easyssh.ops.** { *; }
-keep class in.pranavakshit.easyssh.security.** { *; }
-keep class in.pranavakshit.easyssh.auto.** { *; }
-keep class in.pranavakshit.easyssh.services.** { *; }
-keep class in.pranavakshit.easyssh.remote.** { *; }

# Gson reflection
-keep class sun.misc.Unsafe { *; }
-keep class com.google.gson.** { *; }
-keepclassmembers class * {
    @com.google.gson.annotations.SerializedName <fields>;
}

# SSHJ & JZlib/EdDSA/reflection-loaded ciphers, MACs, KEX, key formats
-keep class com.hierynomus.sshj.** { *; }
-keep class net.schmizz.sshj.** { *; }
-keep class com.hierynomus.asn1.** { *; }
-keep class com.hierynomus.security.** { *; }
-dontwarn com.hierynomus.**
-dontwarn net.schmizz.**
-dontwarn com.jcraft.jzlib.**
-dontwarn net.i2p.crypto.eddsa.**
-dontwarn org.ietf.jgss.**

# BouncyCastle JCE provider & crypto algorithms
-keep class org.bouncycastle.** { *; }
-dontwarn org.bouncycastle.**
-dontwarn javax.naming.**
-dontwarn java.lang.management.**

# SLF4J & logback-android
-keep class org.slf4j.** { *; }
-keep class ch.qos.logback.** { *; }
-dontwarn ch.qos.logback.**
-dontwarn org.slf4j.**
-dontwarn javax.mail.**
-dontwarn org.codehaus.janino.**

# Android Auto Car App Library
-keep class androidx.car.app.** { *; }
-dontwarn androidx.car.app.**

# ZXing QR Code generator (2FA setup)
-keep class com.google.zxing.** { *; }
-dontwarn com.google.zxing.**
