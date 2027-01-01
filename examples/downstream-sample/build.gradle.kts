/*
 * 下游接入样例的构建脚本。
 *
 * 关键点：这里只出现 cc.wecraft:octant-api:<版本> 的仓库坐标，不引用 project(":octant-api")，
 * 也不引用 files("libs/...")；改版本只需 -PoctantApiVersion=x.y.z。
 *
 * octant-api 的 Spigot API / Adventure 依赖是 compileOnly，不会写进它发布的 POM
 * （运行期由服务端提供），所以下游要按自己服务的版本自行声明这两个 compileOnly。
 */
plugins {
    java
}

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(21)
    }
}

val octantApiVersion = providers.gradleProperty("octantApiVersion").orElse("1.4.0").get()
version = octantApiVersion
// 与根工程 gradle.properties 的 spigotApi121 保持一致：写上游快照的具体构建（时间戳坐标），
// Gradle 会把它映射到 Spigot 仓库 -SNAPSHOT 目录里的时间戳文件，不随上游新构建漂移。
val spigotApi = providers.gradleProperty("spigotApi").orElse("1.21.11-R0.1-20251231.154832-9").get()

dependencies {
    compileOnly("cc.wecraft:octant-api:$octantApiVersion")
    compileOnly("org.spigotmc:spigot-api:$spigotApi")
    compileOnly("net.kyori:adventure-api:4.26.1")
    compileOnly("net.kyori:adventure-text-serializer-plain:4.26.1")
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.release = 21
}

// 同时携带 Paper（join-classpath）与 Spigot（depend）两份描述符；版本占位由 processResources 展开。
tasks.processResources {
    filesMatching(listOf("plugin.yml", "paper-plugin.yml")) {
        expand("version" to octantApiVersion)
    }
}

tasks.jar {
    archiveBaseName.set("OctantDownstreamSample")
}
