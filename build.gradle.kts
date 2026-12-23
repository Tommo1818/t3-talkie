plugins {
    id("com.android.application") version "9.5.3" apply false
    // Android's plugin compiles Kotlin itself. This only chooses the version it uses.
    id("org.jetbrains.kotlin.android") version "2.3.21" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.3.21" apply false
}
