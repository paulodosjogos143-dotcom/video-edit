# CUTLY release rules
-keepattributes *Annotation*, Signature, InnerClasses, EnclosingMethod

# media3 is shipped with consumer rules; keep unstable API markers quiet.
-dontwarn org.checkerframework.**
-dontwarn javax.annotation.**
-dontwarn com.google.errorprone.**

# Kotlin
-dontwarn kotlin.**
-keepclassmembers class **$WhenMappings { <fields>; }
