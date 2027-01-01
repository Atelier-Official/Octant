/*
 * probe-alpha：P0 类共享探针 A。
 *
 * 只编译、不打包 Octant API：两个探针必须在运行期通过 join-classpath
 * 共享核心构件里的同一份 API 类。若这里改成 implementation 并把 API 打进
 * 自己的 jar，探测结果就会失真。
 */
plugins {
    java
}

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(21)
    }
}

// 探针只验证 1.21 线的类共享；编译基线改为 Spigot API，确保探针自己
// 也不依赖 Paper 扩展（Paper 端仍按 paper-plugin.yml 加载）。
val spigotApi121 = project.property("spigotApi121") as String

dependencies {
    compileOnly("org.spigotmc:spigot-api:$spigotApi121")
    compileOnly("net.kyori:adventure-api:4.26.1")
    compileOnly(project(":octant-api"))
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.release = 21
}

tasks.processResources {
    inputs.property("version", project.version)
    filesMatching(listOf("paper-plugin.yml", "plugin.yml")) {
        expand("version" to project.version)
    }
}
