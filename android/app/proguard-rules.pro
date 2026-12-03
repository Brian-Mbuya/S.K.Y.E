# Release shrinking (2026-12-01: the install was 36 MB of unshrunk code). Unused library code is removed; nothing is
# renamed, so stack traces, reflection and JSON field names stay exactly as written.
-dontobfuscate

# Skye's own code is kept whole: Room entities, @Serializable models, Retrofit interfaces, workers and receivers are
# reached by reflection or by name from the manifest and the JSON files on the phone.
-keep class com.jarvis.app.** { *; }

# The on-phone model runtime calls back into Java from native code.
-keep class com.google.ai.edge.** { *; }
-keepclasseswithmembernames class * { native <methods>; }

# Retrofit / OkHttp / kotlinx.serialization keep what their own consumer rules ask; these quiet optional-dependency warnings.
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
-dontwarn javax.annotation.**
-dontwarn kotlin.Unit
-dontwarn retrofit2.KotlinExtensions*
-keepattributes Signature, InnerClasses, EnclosingMethod, *Annotation*, Exceptions
-keep,allowshrinking interface retrofit2.Call
-keep,allowshrinking class kotlin.coroutines.Continuation
