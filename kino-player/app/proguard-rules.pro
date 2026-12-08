# Keep Kotlin Serialization models
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt

-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.vela.player.**$$serializer { *; }
-keepclassmembers class com.vela.player.** {
    *** Companion;
}
-keepclasseswithmembers class com.vela.player.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# Keep NextLib JNI native classes & callbacks
-keep class io.github.anilbeesetti.nextlib.** { *; }
# ass-kt supplies exact keeps for its six JNI bridge classes.
# AssMatroskaExtractor reflects on MatroskaExtractor.extractorOutput & subtitleSample (kept below),
# and VelaPlayerManager matches AssRenderer by renderer.name. Verify post-R8 with tools/check_release.py.
-keep class io.github.peerless2012.ass.media.extractor.AssMatroskaExtractor { *; }
-keep class io.github.peerless2012.ass.media.render.AssRenderer { *; }

# Keep Media3 reflection / custom renderers (including MatroskaExtractor fields used by ass-media)
-keep class androidx.media3.** { *; }


# Keep libtorrent4j SWIG JNI classes & native callbacks
-keep class org.libtorrent4j.** { *; }
-dontwarn org.libtorrent4j.**

# Keep Room entities & DAOs
-keep class * extends androidx.room.RoomDatabase
-dontwarn androidx.room.paging.**

# Strip debug logs in release builds
-assumenosideeffects class android.util.Log {
    public static boolean isLoggable(java.lang.String, int);
    public static int v(...);
    public static int d(...);
    public static int i(...);
}
