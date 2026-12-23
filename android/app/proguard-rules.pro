# R8 rules for the release build. The libraries in use (Compose, CameraX, ML Kit through Play
# services, coroutines) ship their own rules; the app itself uses no reflection.

# Keep class and method names in stack traces readable in crash reports and the session log.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
