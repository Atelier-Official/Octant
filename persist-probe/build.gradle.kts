/*
 * persist-probe：持久化演练专用探针（不随 dist 发布）。
 *
 * 只编译、不打包 Octant API：运行时通过 join-classpath 共享内核里的同一份 API，
 * 命令直接读写生产 DataService，用于真实服务端的持久化、冷备与回滚演练。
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

dependencies {
    compileOnly("org.spigotmc:spigot-api:$spigotApi121")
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
