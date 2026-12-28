# Looked up by name, by the database driver itself and from its native library.
-keep class org.sqlite.** { *; }
-dontwarn org.sqlite.**
-dontwarn org.slf4j.**
-dontwarn org.graalvm.**
-dontnote **
