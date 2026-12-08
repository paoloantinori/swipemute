plugins {
    id("com.android.application") version "9.5.1" apply false
    // AGP 9 has Kotlin built in; this plugin also picks the Kotlin version it uses.
    id("org.jetbrains.kotlin.plugin.compose") version "2.4.21" apply false
}
