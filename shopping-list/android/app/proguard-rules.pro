# kotlinx.serialization keeps generated serializers via its bundled rules; keep our models' names stable too.
-keep,includedescriptorclasses class com.sharedlist.shopping.data.**$$serializer { *; }
-keepclassmembers class com.sharedlist.shopping.data.** {
    *** Companion;
}
-keepclasseswithmembers class com.sharedlist.shopping.data.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-dontwarn okhttp3.internal.platform.**
-dontwarn org.bouncycastle.**
-dontwarn org.conscrypt.**
-dontwarn org.openjsse.**
