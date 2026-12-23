plugins {
    kotlin("multiplatform")
    id("com.android.library")
    kotlin("plugin.serialization") version "2.0.21"
    id("org.jetbrains.kotlin.plugin.compose")
}

kotlin {
    jvm {
        compilations.all {
            kotlinOptions.jvmTarget = "17"
        }
    }

    androidTarget {
        compilations.all {
            kotlinOptions.jvmTarget = "17"
        }
    }

    sourceSets {
        val ktorVersion = "2.3.12"
        val coroutinesVersion = "1.9.0"
        val serializationVersion = "1.7.3"

        commonMain.dependencies {
            implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:$coroutinesVersion")
            implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:$serializationVersion")
            implementation("io.ktor:ktor-client-core:$ktorVersion")
            implementation("io.ktor:ktor-client-content-negotiation:$ktorVersion")
            implementation("io.ktor:ktor-serialization-kotlinx-json:$ktorVersion")
        }

        jvmMain.dependencies {
            implementation("io.ktor:ktor-client-cio:$ktorVersion")
            implementation("org.slf4j:slf4j-simple:2.0.16")
            // compose compiler 插件全局作用于所有 KMP target，JVM 编译 IR 阶段会在
            // classpath 上找 compose runtime；compileOnly 只为通过检查，不进服务端 jar。
            compileOnly("androidx.compose.runtime:runtime:1.7.6")
        }

        androidMain.dependencies {
            implementation("io.ktor:ktor-client-okhttp:$ktorVersion")
            // 开服 UI 做在 AAR 里（androidMain），火把只负责加载入口 Composable。
            // 版本与火把启动器对齐，避免宿主与库的 Compose 版本冲突。
            val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
            implementation(composeBom)
            implementation("androidx.compose.ui:ui")
            implementation("androidx.compose.foundation:foundation")
            implementation("androidx.compose.material3:material3")
            implementation("androidx.compose.material:material-icons-extended")
            implementation("androidx.activity:activity-compose:1.9.3")
            implementation("androidx.core:core-ktx:1.13.1")
            implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
            implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
        }

        commonTest.dependencies {
            implementation(kotlin("test"))
        }
    }
}

android {
    namespace = "com.torch.mcserver"
    compileSdk = 34
    defaultConfig {
        minSdk = 24
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

// 直接运行 JVM 服务端（开发用）
tasks.register<JavaExec>("runServer") {
    group = "application"
    classpath = kotlin.targets["jvm"].compilations["main"].runtimeDependencyFiles!! +
        kotlin.targets["jvm"].compilations["main"].output.allOutputs
    mainClass.set("com.torch.mcserver.MainKt")
}

// JVM 独立可执行 JAR（含依赖），供 Linux `java -jar` 运行
tasks.register<Jar>("fatJar") {
    archiveBaseName.set("torch-server")
    archiveClassifier.set("all")
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    val jvmCompilation = kotlin.targets["jvm"].compilations["main"]
    from(jvmCompilation.output.allOutputs)
    dependsOn(jvmCompilation.compileTaskProvider)
    from({
        jvmCompilation.runtimeDependencyFiles?.filter { it.isFile }?.map {
            if (it.isDirectory) it else zipTree(it)
        } ?: emptyList()
    })
    manifest {
        attributes["Main-Class"] = "com.torch.mcserver.MainKt"
    }
}
