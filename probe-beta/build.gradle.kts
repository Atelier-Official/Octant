/*
 * probe-beta：P0 类共享探针 B。
 *
 * 与 alpha 对称配置：compileOnly 依赖 API，运行期靠 join-classpath
 * 共享 Octant 核心构件里的类。两个插件都不得自带 octant-api。
 */
plugins {
    java
}

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(21)
    }
}

// 探针只验证 1.21 线的类共享；编译基线改为 Spigot API。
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
