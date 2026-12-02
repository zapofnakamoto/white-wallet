
# SQLCipher: its native library calls back into these classes by name.
-keep class net.zetetic.database.** { *; }

# kmp-tor's kmp-process reads its own process id through java.lang.management on a desktop JVM only (not on Android, where the
# classes don't exist and that path isn't taken).
-dontwarn java.lang.management.ManagementFactory
-dontwarn java.lang.management.RuntimeMXBean
