# Both builds. R8 only leaves out what is never reached; names stay, so a crash report can be read.
-dontobfuscate
-keepattributes SourceFile,LineNumberTable
# What Android starts by the names in the manifest.
-keep class * extends android.app.Application { <init>(); }
-keep class * extends android.app.Activity { <init>(); }
-keep class * extends android.app.Service { <init>(); }
-keep class * extends android.content.BroadcastReceiver { <init>(); }
