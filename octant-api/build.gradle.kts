/*
 * octant-api：下游插件唯一允许编译依赖的契约模块。
 *
 * - 使用 java-library 而不是 java，是为了 sourcesJar 与 api/implementation 语义清晰；
 * - toolchain 固定 Java 21：API 要能被 1.21 线与 26 线同时消费，
 *   不能跟随 26 线的 Java 25 抬高门槛；
 * - P0–P3 的 API 只包含模块/能力/服务契约；P4 的 item 契约引入 ItemStack，
 *   因此从 P4 起增加 compileOnly(spigot-api)，绝不使用 implementation。
 * - maven-publish（1.3.0 起）：对外坐标 cc.wecraft:octant-api:<ver>，随附
 *   sources 与 javadoc 构件；publishToMavenLocal 写 ~/.m2，
 *   publishAllPublicationsToProjectRepoRepository 写仓库根 repo/（已 gitignore），
 *   两者都不进 build 任务链，由发布者显式触发。
 */
plugins {
    `java-library`
    `maven-publish`
}

val spigotApi121 = project.property("spigotApi121") as String

dependencies {
    // 文本契约需要 Adventure 的 Component/Style 类型；运行期由 Paper 或
    // Spigot plugin.yml libraries 提供，因此 compileOnly。
    compileOnly("net.kyori:adventure-api:4.26.1")
    compileOnly("net.kyori:adventure-text-serializer-plain:4.26.1")

    // API 以 Bukkit/Spigot 为基线；只编译期可见，运行期由服务端提供。
    compileOnly("org.spigotmc:spigot-api:$spigotApi121")
}

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(21)
    }
    withSourcesJar()
    // 1.3.0 起随附 javadoc 构件：下游 IDE 里悬停即可看契约说明。
    withJavadocJar()
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.release = 21
}

tasks.javadoc {
    options.encoding = "UTF-8"
    // 缺注释不阻断发布；真正的断链/错标（如 @param 与参数不符）仍会让任务失败。
    (options as StandardJavadocDocletOptions).addBooleanOption("Xdoclint:all,-missing", true)
}

publishing {
    publications {
        create<MavenPublication>("octantApi") {
            from(components["java"])
            artifactId = "octant-api"
            pom {
                name.set("Octant API")
                description.set("Octant（诸天承典）下游插件公开契约：模块、能力、服务与值对象")
                url.set("https://github.com/Atelier-Official/Octant")
                inceptionYear.set("2026")
                licenses {
                    license {
                        name.set("MIT License")
                        url.set("https://opensource.org/licenses/MIT")
                    }
                }
                developers {
                    developer {
                        id.set("Atelier-Official")
                        name.set("Atelier-Official")
                        url.set("https://github.com/Atelier-Official")
                    }
                }
            }
        }
    }
    repositories {
        // 开发机/内网文件仓库：发布后下游以 maven { url = uri(".../repo") } 消费。
        maven {
            name = "projectRepo"
            url = rootProject.layout.projectDirectory.dir("repo").asFile.toURI()
        }
        // 可选远端仓库：-PoctantPublishUrl=... [-PoctantPublishUsername=... -PoctantPublishPassword=...]
        val publishUrl = providers.gradleProperty("octantPublishUrl").orNull
        if (!publishUrl.isNullOrBlank()) {
            maven {
                name = "remote"
                url = uri(publishUrl)
                val user = providers.gradleProperty("octantPublishUsername").orNull
                val pass = providers.gradleProperty("octantPublishPassword").orNull
                if (!user.isNullOrBlank() && !pass.isNullOrBlank()) {
                    credentials {
                        username = user
                        password = pass
                    }
                }
            }
        }
    }
}
