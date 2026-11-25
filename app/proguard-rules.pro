# Keep LiteRT and Kotlin coroutines intact
-keep class org.tensorflow.lite.** { *; }
-dontwarn org.tensorflow.lite.**
