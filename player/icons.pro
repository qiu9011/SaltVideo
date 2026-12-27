# Trim unused Material icon getters only. Keep application, JNI and reflective dependencies intact.
-dontobfuscate
-dontoptimize
-keep class !androidx.compose.material.icons.**,** { *; }
-keepattributes *
# Optional desktop expression filters and Kerberos integration of SMB dependencies.
-dontwarn javax.el.**
-dontwarn org.ietf.jgss.**
