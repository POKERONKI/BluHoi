# BluHoi keeps its own hot paths free of reflection; nothing to strip beyond defaults.
-keep class com.bluhoi.app.core.PadState { *; }
-keep class com.bluhoi.app.audio.BluHoiAudioService { *; }
-dontwarn javax.annotation.**
-dontwarn org.jetbrains.annotations.**
