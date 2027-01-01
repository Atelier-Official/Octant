/*
 * octant-core：1.21 线内核构件。
 *
 * 源集结构：
 * - src/common/java      1.21 与 26 共用的内核代码，以 Spigot/Bukkit API 编译；
 * - src/common-paper/java Paper 库加载器，只在 paperLoader 源集编译；
 * - src/platform-v121    只在 1.21 构件里编译的 Paper loader；
 * - src/main/resources    本构件的 paper-plugin.yml 与 plugin.yml。
 *
 * 关键决策：不引入 Shadow 插件，用自定义 octantJar 把 octant-api 的 class
 * 合并进核心 jar。原因是 P0 只需要合并一个无依赖的 API jar，引入 Shadow
 * 会让构建链多一层插件版本与 relocate 规则，收益不成比例。
 */
plugins {
    java
}

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(21)
    }
}

sourceSets {
    main {
        java {
            // 用 setSrcDirs 覆盖默认 src/main/java，避免同一份资源被扫描两次。
            // 公共源码以 Spigot/Bukkit API 编译，不把 Paper 扩展混进基线。
            setSrcDirs(listOf("src/common/java"))
        }
        resources {
            setSrcDirs(listOf("src/common/resources", "src/main/resources"))
        }
    }
    // Paper 专属 loader 与库加载器单独编译：它们必须看到 Paper API，
    // 但不能污染 main 的 Spigot 编译基线。
    create("paperLoader") {
        java {
            setSrcDirs(listOf("src/common-paper/java", "src/platform-v121/java"))
        }
    }
}

// 1.21 线以 Spigot/Bukkit API 为编译基线；Paper 扩展只在 paperLoader 源集使用。
val spigotApi121 = project.property("spigotApi121") as String
val paperApi121 = project.property("paperApi121") as String

dependencies {
    // Spigot API 只编译期可见：运行期由 Spigot/Paper 服务端提供。
    compileOnly("org.spigotmc:spigot-api:$spigotApi121")
    // Adventure 在 Paper 自带；Spigot 由 plugin.yml libraries 加载。
    compileOnly("net.kyori:adventure-api:4.26.1")
    compileOnly("net.kyori:adventure-text-minimessage:4.26.1")
    compileOnly("net.kyori:adventure-text-serializer-legacy:4.26.1")
    compileOnly("net.kyori:adventure-text-serializer-plain:4.26.1")

    // API 需要参与编译；octantJar 会手工把它的 class 合并进来。
    implementation(project(":octant-api"))

    // Paper 插件 loader 与库加载器依赖 Paper API（含 Adventure）。
    "paperLoaderCompileOnly"("io.papermc.paper:paper-api:$paperApi121")

    // —— 纯 JVM 单元测试（1.3.0，轮 3 起）——
    // 只覆盖不依赖 Bukkit 服务端的纯逻辑：text 解析器 / action 编译器 / stat 容器 / tx 账本、票据与幂等。
    // 运行期补齐 Bukkit/Adventure 类：FileIdempotencyService 用 YamlConfiguration 读写本地文件，
    // 不启动服务端；测试代码本身不 import org.bukkit 的实现类（除该文件外）。
    testImplementation("org.junit.jupiter:junit-jupiter:5.12.2")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:1.12.2")
    testImplementation("org.spigotmc:spigot-api:$spigotApi121")
    testImplementation("net.kyori:adventure-api:4.26.1")
    testImplementation("net.kyori:adventure-text-serializer-plain:4.26.1")
    // ActionExecution 的消息阶段用 legacy 序列化发送聊天文本，运行单测需补齐该实现。
    testRuntimeOnly("net.kyori:adventure-text-serializer-legacy:4.26.1")
}

tasks.named<Test>("test") {
    useJUnitPlatform()
    // 失败时直接把断言栈打到控制台；完整报告仍在 build/reports/tests/test。
    testLogging {
        events("failed", "skipped")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
        showStandardStreams = false
    }
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.release = 21
}

// 把 paper-plugin.yml 里的 ${version} 替换为真实版本，避免产物版本与描述符不一致。
tasks.processResources {
    // 版本号是 expand 的隐式输入；显式登记后改 gradle.properties 会触发重跑，
    // 避免产物名已是新版本、描述符仍是旧版本。
    inputs.property("version", project.version)
    filesMatching(listOf("paper-plugin.yml", "plugin.yml")) {
        expand("version" to project.version)
    }
}

val apiJar = project(":octant-api").tasks.named<org.gradle.api.tasks.bundling.Jar>("jar")

/*
 * 内核发布物：
 * - 包含本模块 classes 与 resources；
 * - 解压 octant-api.jar，把 API 类平铺进同一 jar；
 * - 排除 MANIFEST，避免覆盖本构件自己的清单；
 * - duplicatesStrategy=EXCLUDE 防止 API 与本模块出现同名 META-INF 条目时报错。
 */
val octantJar by tasks.registering(org.gradle.api.tasks.bundling.Jar::class) {
    dependsOn(tasks.classes, tasks.named("paperLoaderClasses"), apiJar)
    archiveBaseName.set("Octant")
    archiveClassifier.set("mc1.21")
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE

    from(sourceSets.main.get().output)
    from(sourceSets["paperLoader"].output)
    from({ zipTree(apiJar.get().archiveFile.get().asFile) }) {
        exclude("META-INF/MANIFEST.MF")
    }
}

// 让常规 build 也产出内核 jar，而不是只产出未合并 API 的默认 jar。
tasks.named("assemble") {
    dependsOn(octantJar)
}
