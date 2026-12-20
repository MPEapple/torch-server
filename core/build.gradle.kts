plugins {
    kotlin("multiplatform")
    id("com.android.library")
    kotlin("plugin.serialization") version "2.0.21"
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
        }

        androidMain.dependencies {
            implementation("io.ktor:ktor-client-okhttp:$ktorVersion")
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
