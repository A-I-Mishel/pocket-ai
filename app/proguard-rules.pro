# Add project specific ProGuard rules here.
# You can control the set of applied configuration files using the
# proguardFiles setting in build.gradle.
#
# For more details, see
#   http://developer.android.com/guide/developing/tools/proguard.html

# Gson relies on runtime annotations and generic signatures. Without these,
# release builds serialize obfuscated names and AI API calls silently break.
-keepattributes Signature
-keepattributes *Annotation*

# Keep every field that has an explicit JSON name, regardless of obfuscation.
-keepclassmembers,allowobfuscation class * {
    @com.google.gson.annotations.SerializedName <fields>;
}

# Explicitly keep the fields of all Gson-serialized models. These classes are
# written to disk or sent over the network, so field names must stay stable.
-keep class com.pocketai.pocket.ai.GroqRequest { <fields>; }
-keep class com.pocketai.pocket.ai.GroqMessage { <fields>; }
-keep class com.pocketai.pocket.ai.GroqResponse { <fields>; }
-keep class com.pocketai.pocket.ai.Choice { <fields>; }
-keep class com.pocketai.pocket.ai.GroqResponseMessage { <fields>; }
-keep class com.pocketai.pocket.ai.EmbeddingRequest { <fields>; }
-keep class com.pocketai.pocket.ai.EmbeddingContent { <fields>; }
-keep class com.pocketai.pocket.ai.EmbeddingPart { <fields>; }
-keep class com.pocketai.pocket.ai.EmbeddingResponse { <fields>; }
-keep class com.pocketai.pocket.ai.ContentEmbedding { <fields>; }
-keep class com.pocketai.pocket.Message { <fields>; }
-keep class com.pocketai.pocket.vault.VaultEntry { <fields>; }
-keep class com.pocketai.pocket.vault.SecurityQuestion { <fields>; }

# PdfBox-Android loads fonts/resources reflectively.
-keep class com.tom_roush.pdfbox.** { *; }
-dontwarn com.tom_roush.pdfbox.**
-dontwarn org.apache.pdfbox.**

# Uncomment this to preserve the line number information for
# debugging stack traces.
#-keepattributes SourceFile,LineNumberTable

# If you keep the line number information, uncomment this to
# hide the original source file name.
#-renamesourcefileattribute SourceFile