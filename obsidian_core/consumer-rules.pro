-keep class com.example.engine.adblock.AdBlockBridge {
    native <methods>;
}

-keep class androidx.webkit.ServiceWorkerClientCompat
-keep class * extends androidx.webkit.ServiceWorkerClientCompat {
    public *;
}

-keep class androidx.webkit.WebViewClientCompat
-keep class * extends androidx.webkit.WebViewClientCompat {
    public *;
}

-keep,includedescriptorclasses class com.example.engine.adblock.CosmeticInjectionController$DomScanPayload** { *; }
