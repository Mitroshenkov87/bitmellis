# Add project specific ProGuard rules here.
# By default, the flags in this file are appended to flags specified
# in /opt/android-sdk/tools/proguard/proguard-android.txt
# You can edit the include path and order by changing the proguardFiles
# directive in build.gradle.
#
# For more details, see
#   http://developer.android.com/guide/developing/tools/proguard.html

# Add any project specific keep options here:

# If your project uses WebView with JS, uncomment the following
# and specify the fully qualified class name to the JavaScript interface
# class:
#-keepclassmembers class fqcn.of.javascript.interface.for.webview {
#   public *;
#}
-dontobfuscate
-keep class org.libtorrent4j.swig.libtorrent_jni {*;}
-keep class org.proninyaroslav.libretorrent.** {*;}
-keep class org.nanohttpd.** {*;}
# BitMellis: GeckoView uses JNI and reflection heavily; keep it whole.
-keep class org.mozilla.** { *; }
-dontwarn org.mozilla.**
# libtorrent4j SWIG bindings and director callbacks are called from native code.
-keep class org.libtorrent4j.** { *; }
# BitMellis: libVLC uses JNI and native callbacks; keep it and its medialibrary whole.
-keep class org.videolan.libvlc.** { *; }
-keep class org.videolan.medialibrary.** { *; }
# BitMellis: JNA (TorrentInputStream reads piece buffers via com.sun.jna.Pointer).
# libjnidispatch looks up JNA classes, fields ("peer") and methods by name from native code.
-keep class com.sun.jna.** { *; }
-keepclassmembers class * extends com.sun.jna.** { public *; }
-dontwarn java.awt.**

# BitMellis fix17: tor-android ships no consumer rules; TorService's native
# methods are bound by JNI symbol names (org.torproject.jni.TorService.*) and
# jtorctl (net.freehaven.tor.control) is kept whole alongside it.
-keep class org.torproject.jni.** { *; }
-keep class net.freehaven.tor.control.** { *; }
# IPtProxy (gomobile) ships its own -keep go.** / IPtProxy.** rules.
