# Add project specific ProGuard rules here.
# You can control the set of applied configuration files using the
# proguardFiles setting in build.gradle.
#
# For more details, see
#   http://developer.android.com/guide/developing/tools/proguard.html

# If your project uses WebView with JS, uncomment the following
# and specify the fully qualified class name to the JavaScript interface
# class:
#-keepclassmembers class fqcn.of.javascript.interface.for.webview {
#   public *;
#}

# Uncomment this to preserve the line number information for
# debugging stack traces.
#-keepattributes SourceFile,LineNumberTable

# If you keep the line number information, uncomment this to
# hide the original source file name.
#-renamesourcefileattribute SourceFile
# Native bindings resolve names at runtime. Persisted Gson fields must survive upgrades.
# HEV registers the entire method table during JNI_OnLoad, including methods
# with no Kotlin callers. The default keepclasseswithmembernames allows shrinking.
-keep class com.v2ray.ang.service.TProxyService {
    private static native <methods>;
}
-keepattributes Signature,InnerClasses,EnclosingMethod,*Annotation*
-keep class go.** { *; }
-keep class libv2ray.** { *; }
-keep class com.sun.jna.** { *; }
-keep class com.v2ray.ang.rustcore.** { *; }
# Gson instantiates these bridge models from Rust JSON without direct constructor calls.
-keep class com.v2ray.ang.handler.RustBackend$DnsRoute { *; }
-keep class com.v2ray.ang.handler.RustBackend$ParsedLink { *; }
-keep class com.v2ray.ang.dto.** { *; }
-keep class com.v2ray.ang.enums.** { *; }
-keepclassmembers class com.v2ray.ang.** { <fields>; }

# JNA desktop-only AWT helpers are never called on Android.
-dontwarn java.awt.Component
-dontwarn java.awt.GraphicsEnvironment
-dontwarn java.awt.HeadlessException
-dontwarn java.awt.Window
