plugins {
    id("com.android.library") version "9.5.2" apply false
    id("com.android.application") version "9.5.2" apply false
    id("org.jetbrains.kotlin.jvm") version "2.4.21" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.4.21" apply false
}

allprojects {
    group = "com.cohorly"
    version = "0.6.0"
}
