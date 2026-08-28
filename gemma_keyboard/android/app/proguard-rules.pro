# Keep the IME so the system can instantiate it from the manifest.
-keep class com.gemmaboard.gemma_keyboard.FlashKeyboardService { *; }
-keep class com.gemmaboard.gemma_keyboard.MainActivity { *; }

-keepclassmembers class * extends android.inputmethodservice.InputMethodService {
    public *;
    protected *;
}

-keep class * implements io.flutter.plugin.common.MethodChannel$MethodCallHandler { *; }

-keep class io.flutter.plugins.sharedpreferences.** { *; }
-keep class io.flutter.plugins.permissionhandler.** { *; }

-dontwarn com.google.errorprone.annotations.**
-dontwarn javax.annotation.**
-dontwarn org.checkerframework.**

-keepattributes Signature
-keepattributes *Annotation*
-keepattributes EnclosingMethod
-keepattributes InnerClasses
-keepattributes Exceptions
