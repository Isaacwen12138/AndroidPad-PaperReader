# ProGuard / R8 rules for PaperReader
-keepattributes *Annotation*, Signature, InnerClasses, EnclosingMethod
-keep class com.paperreader.data.remote.** { *; }
-keep class com.shockwave.pdfium.** { *; }
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
