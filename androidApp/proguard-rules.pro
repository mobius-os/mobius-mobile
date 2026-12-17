# R8 rules for the release build. Libraries (Compose, Ktor, kotlinx.serialization, Firebase)
# ship their own rules; add project-specific ones here.

# Keep file names and line numbers so crash stack traces can be retraced with the mapping
# file (bundled into the .aab, so Google Play deobfuscates them automatically).
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# Glance makes the home-screen widget's tap handler from its class name (actionRunCallback).
-keep class you.mobius.app.widgets.WidgetTapCallback { <init>(); }
