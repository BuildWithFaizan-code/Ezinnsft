# Keep AIDL classes and JNI callbacks
-keep class com.ezinn.kiosk.hardware.jni.** { *; }
-keepclassmembers class com.ezinn.kiosk.hardware.jni.** { *; }
-keep class product.idcard.android.** { *; }
-keepclassmembers class product.idcard.android.** { *; }
-keep interface com.ezinn.kiosk.hardware.IKioskHardwareService { *; }
-keep interface com.ezinn.kiosk.hardware.IHardwareEventListener { *; }
-keep class * implements android.os.Parcelable { *; }
