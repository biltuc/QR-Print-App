# Keep WebView JS Bridge & ML Kit classes
-keep class com.google.mlkit.** { *; }
-keepclassmembers class com.qrprint.customer.MainActivity$QRPrintBridge {
    @android.webkit.JavascriptInterface <methods>;
}
