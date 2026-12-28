plugins {
    id("com.android.application") version "8.7.3" apply false
    // libmpv is built with Kotlin 2.2, so the whole build moved to 2.2.
    id("org.jetbrains.kotlin.android") version "2.2.21" apply false
    id("com.google.devtools.ksp") version "2.2.21-2.0.5" apply false
}
