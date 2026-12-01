# ProGuard / R8 rules for PaperReader
-keepattributes *Annotation*, Signature, InnerClasses, EnclosingMethod
-keep class com.paperreader.data.remote.** { *; }
-keep class io.legere.pdfiumandroid.** { *; }
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
