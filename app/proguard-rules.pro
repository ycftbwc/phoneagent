# Keep Shizuku AIDL and UserService classes intact under R8
-keep class dev.phoneagent.app.shizuku.** { *; }
-keep interface dev.phoneagent.app.shizuku.** { *; }

# Keep kotlinx.serialization serializers
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** { *** Companion; }
-keepclasseswithmembers class kotlinx.serialization.json.** { kotlinx.serialization.KSerializer serializer(...); }
-keep,includedescriptorclasses class dev.phoneagent.app.gemini.**$$serializer { *; }
-keepclassmembers class dev.phoneagent.app.gemini.** { *** Companion; }
-keepclasseswithmembers class dev.phoneagent.app.gemini.** { kotlinx.serialization.KSerializer serializer(...); }

# Strip local source file paths and line numbers only? Keep concise generic source tags without leaking build machine paths
-renamesourcefileattribute SourceFile
-keepattributes SourceFile,LineNumberTable
