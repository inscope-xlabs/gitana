# Gitana R8 / ProGuard rules: a skeleton that grows one section at a time.
#
# Policy
#  - Stage 1 (this file): R8 shrinks, optimises and obfuscates our own code. Third-party libraries
#    that use reflection are kept whole until a release has shown that a rule can be narrowed.
#  - A rule is added only for a reason written beside it: a crash, a missing-class error, or a
#    library's documented requirement.
#  - How to grow this file, and what to test on each release: docs/r8-rules.md.
#  - proguard-android-optimize.txt is applied before this file (see app/build.gradle.kts).

# ---------------------------------------------------------------------------------------------
# 1. Crash reports: keep file names and line numbers so Play can de-obfuscate stack traces with
#    the mapping file that is packed into the .aab.
# ---------------------------------------------------------------------------------------------
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# ---------------------------------------------------------------------------------------------
# 2. Attributes that reflection-based libraries read at run time.
# ---------------------------------------------------------------------------------------------
-keepattributes Signature,InnerClasses,EnclosingMethod,Exceptions
-keepattributes RuntimeVisibleAnnotations,RuntimeVisibleParameterAnnotations,AnnotationDefault

# ---------------------------------------------------------------------------------------------
# 3. kotlinx.serialization (bridge:relay, bridge:github, bbranch, task:contract).
#    Broad on purpose: every @Serializable class and its generated serializer is kept. Field names
#    are JSON keys, so obfuscating them gives nothing. Narrow later, per package, after a release.
# ---------------------------------------------------------------------------------------------
-keep @kotlinx.serialization.Serializable class ** { *; }
-keepclassmembers class **$$serializer { *; }
-dontwarn kotlinx.serialization.internal.ClassValueParametrizedCache**

# ---------------------------------------------------------------------------------------------
# 4. Room (bridge:storage, bbranch). Room's own consumer rules cover most of this; the lines below
#    keep the generated database and the entity classes that its generated code reads by name.
# ---------------------------------------------------------------------------------------------
-keep class * extends androidx.room.RoomDatabase
-keepclassmembers @androidx.room.Entity class * { *; }

# ---------------------------------------------------------------------------------------------
# 5. Ktor server (bridge:local): the local HTTP listener. Kept whole (engine, plugins and the
#    service-loaded parts). The dontwarns are for JVM classes that Android does not have.
# ---------------------------------------------------------------------------------------------
-keep class io.ktor.** { *; }
-keepclassmembers class io.ktor.** { volatile <fields>; }
-dontwarn java.lang.management.**
-dontwarn org.slf4j.impl.StaticLoggerBinder

# ---------------------------------------------------------------------------------------------
# 6. OkHttp (bridge:relay, bbranch). OkHttp ships its own consumer rules; these optional TLS
#    providers are absent on Android and only produce warnings.
# ---------------------------------------------------------------------------------------------
-dontwarn okhttp3.internal.platform.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# ---------------------------------------------------------------------------------------------
# 7. Our own code (com.inscopexlabs.gitana.**): obfuscated, nothing kept yet.
#    Add a -keep here only for code that is found by name at run time: reflection, ServiceLoader,
#    JNI, or a class name that is stored or shown. None is known today.
#    First-release watch-list (see docs/r8-rules.md): javaClass.simpleName in user-visible error
#    messages will read as short letters instead of class names. That is cosmetic.
# ---------------------------------------------------------------------------------------------

# ---------------------------------------------------------------------------------------------
# 8. Not in the app today. When :gitclient (JGit) is added as a dependency of :app, add a section
#    here: JGit reads configuration and loads services by name, so start with
#    -keep class org.eclipse.jgit.** { *; } and the dontwarns that missing_rules.txt asks for.
# ---------------------------------------------------------------------------------------------
