# Pin Wake release obfuscation & shrinking rules

# Keep Retrofit service interfaces and Moshi @JsonClass DTOs
-keepattributes Signature,InnerClasses,EnclosingMethod
-keepattributes RuntimeVisibleAnnotations,RuntimeVisibleParameterAnnotations
-keepclassmembers,allowshrinking,allowobfuscation interface * {
    @retrofit2.http.* <methods>;
}
-keep @com.squareup.moshi.JsonClass class * { *; }
-keep class com.example.data.remote.dto.** { *; }
-keep class com.example.util.NavigationRouteCache** { *; }
-keep class com.example.util.NavRoute { *; }
-keep class com.example.util.NavPoint { *; }
-keep class com.example.util.NavStep { *; }
-keep class com.example.util.NavLaneHint { *; }
-keep enum com.example.util.TravelProfile { *; }
-keep enum com.example.util.ManeuverIconType { *; }
-keep enum com.example.util.LaneDirection { *; }

# Keep Room database & entities
-keep class * extends androidx.room.RoomDatabase
-keep class com.example.data.local.entity.** { *; }

# Strip debug-only logs in release builds
-assumenosideeffects class android.util.Log {
    public static int d(...);
    public static int v(...);
}
