/*
 * compat-sample：O7 下游安全 Bukkit API 子集的双基线编译样例。
 *
 * 这个子工程不是插件、不进 dist；它只把同一份源码分别放到
 * 1.21.11（JDK 21）与 26.1.2（JDK 25）两版 Spigot API 上编译，
 * 作为 CI 门禁，防止下游安全清单退化成“只在一版能编”。
 */
plugins {
    java
}

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(21)
    }
}

val spigotApi121 = project.property("spigotApi121") as String
val spigotApi26 = project.property("spigotApi26") as String

val compat121: Configuration by configurations.creating {
    isCanBeConsumed = false
    isCanBeResolved = true
}

val compat26: Configuration by configurations.creating {
    isCanBeConsumed = false
    isCanBeResolved = true
}

dependencies {
    compat121("org.spigotmc:spigot-api:$spigotApi121")
    compat121(project(":octant-api"))
    compat26("org.spigotmc:spigot-api:$spigotApi26")
    compat26(project(":octant-api"))
}

// 默认 compileJava 只负责让 java 插件的 classes 生命周期可走通；
// 真正的门禁是下面两个显式 JavaCompile，分别锁 JDK 与 API 版本。
tasks.named<JavaCompile>("compileJava") {
    classpath = compat121
    options.encoding = "UTF-8"
    options.release.set(21)
}

fun registerCompatCompile(name: String, config: Configuration, javaVersion: Int) =
    tasks.register<JavaCompile>(name) {
        group = "verification"
        description = "用 Spigot API + JDK $javaVersion 编译安全 Bukkit API 样例"
        source(fileTree("src/main/java"))
        classpath = config
        destinationDirectory.set(layout.buildDirectory.dir("classes/$name"))
        options.encoding = "UTF-8"
        options.release.set(javaVersion)
        javaCompiler.set(javaToolchains.compilerFor {
            languageVersion = JavaLanguageVersion.of(javaVersion)
        })
    }

val compileCompat121 = registerCompatCompile("compileCompat121", compat121, 21)
val compileCompat26 = registerCompatCompile("compileCompat26", compat26, 25)

val compatCheck by tasks.registering {
    group = "verification"
    description = "O7 双基线编译门禁：1.21.11 + JDK21 / 26.1.2 + JDK25"
    dependsOn(compileCompat121, compileCompat26)
}

tasks.check {
    dependsOn(compatCheck)
}

// 样例没有运行期产物，禁用默认 jar，避免 dist 误收集。
tasks.jar {
    enabled = false
}
