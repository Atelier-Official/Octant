/*
 * octant-core-26：26.x 线内核构件。
 *
 * 单源双线的关键在这里：
 * - 直接复用 octant-core 的 src/common/java，不复制一份内核代码；
 * - 复用的 common-paper 与 v26 loader 进入 paperLoader 源集；
 * - 使用 Java 25 与 26.1 Spigot API 编译公共源码，Paper API 只进 paperLoader；
 * - 26 线仍保留 Paper loader，供 Paper 服务端使用 `join-classpath` 与库加载。
 *
 * 这样 1.21 与 26 的差异被压缩到“loader + 双描述符 + 依赖坐标”，
 * 后续平台差异应继续放进 platform SPI，而不是在 common 里写 if (version)。
 */
plugins {
    java
}

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(25)
    }
}

sourceSets {
    main {
        java {
            // 复用 core 的 common 源集；公共代码保持 Bukkit 基线。
            setSrcDirs(listOf(project(":octant-core").file("src/common/java")))
        }
        resources {
            setSrcDirs(listOf(project(":octant-core").file("src/common/resources"), "src/main/resources"))
        }
    }
    // v26 loader 与 Paper 库加载器单独编译，避免 Paper API 进入公共源码。
    create("paperLoader") {
        java {
            setSrcDirs(listOf(project(":octant-core").file("src/common-paper/java"), "src/main/java"))
        }
    }
}

// 从 gradle.properties 取 26 线坐标。
val spigotApi26 = project.property("spigotApi26") as String
val paperApi26 = project.property("paperApi26") as String

dependencies {
    // 26 线公共源码以 Spigot/Bukkit API 为基线，只编译期可见。
    compileOnly("org.spigotmc:spigot-api:$spigotApi26")
    // Adventure 在 Paper 自带；Spigot 由 plugin.yml libraries 加载。
    compileOnly("net.kyori:adventure-api:5.2.0")
    compileOnly("net.kyori:adventure-text-minimessage:5.2.0")
    compileOnly("net.kyori:adventure-text-serializer-legacy:5.2.0")
    compileOnly("net.kyori:adventure-text-serializer-plain:5.2.0")

    // 与 1.21 构件共用同一份 API；octantJar 会把 API class 合并进来。
    implementation(project(":octant-api"))

    // v26 loader / 库加载器需要 Paper API。
    "paperLoaderCompileOnly"("io.papermc.paper:paper-api:$paperApi26")
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.release = 25
}

tasks.processResources {
    // 与 1.21 线一致：版本号作为显式输入，避免描述符沿用旧版本。
    inputs.property("version", project.version)
    filesMatching(listOf("paper-plugin.yml", "plugin.yml")) {
        expand("version" to project.version)
    }
}

val apiJar = project(":octant-api").tasks.named<org.gradle.api.tasks.bundling.Jar>("jar")

/*
 * 26 线发布物：与 1.21 构件结构一致，只是 classifier 换成 mc26。
 * 产物命名由 Gradle 拼成 Octant-<version>-mc26.jar。
 */
val octantJar by tasks.registering(org.gradle.api.tasks.bundling.Jar::class) {
    dependsOn(tasks.classes, tasks.named("paperLoaderClasses"), apiJar)
    archiveBaseName.set("Octant")
    archiveClassifier.set("mc26")
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE

    from(sourceSets.main.get().output)
    from(sourceSets["paperLoader"].output)
    from({ zipTree(apiJar.get().archiveFile.get().asFile) }) {
        exclude("META-INF/MANIFEST.MF")
    }
}

tasks.named("assemble") {
    dependsOn(octantJar)
}
