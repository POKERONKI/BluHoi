// AGP 9 встраивает поддержку Kotlin, но компилятор Compose всё ещё подключается отдельно.
plugins {
    id("com.android.application") version "9.5.3" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.4.21" apply false
}
