plugins {
    id("com.android.application") version "8.9.1" apply false
    id("org.jetbrains.kotlin.android") version "2.2.10" apply false
    id("org.jetbrains.kotlin.plugin.serialization") version "2.2.10" apply false
    // Compose, for the settings' bottom bar only: Kyant's liquid-glass tabs run on it.
    id("org.jetbrains.kotlin.plugin.compose") version "2.2.10" apply false
}
