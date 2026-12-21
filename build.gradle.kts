plugins {
    kotlin("multiplatform") version "2.0.21" apply false
    id("com.android.library") version "8.5.2" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.0.21" apply false
}

allprojects {
    group = "com.torch.mcserver"
    version = "0.1.0"
}
