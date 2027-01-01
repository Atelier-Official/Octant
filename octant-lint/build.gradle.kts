/*
 * octant-lint：纯 JVM 离线校验（lint）与模拟目标（simulate）工具。
 *
 * 约束：
 * - 不依赖 Bukkit / Paper 运行期，不启动服务端；
 * - 只复用 octant-core 中的纯逻辑类（action 编译器、script 表达式引擎、animation 预设）；
 * - 产出单文件可执行 jar（Main-Class + 内嵌 SnakeYAML 与所需 core/api class），
 *   方便策划与 CI 直接 `java -jar octant-lint-<version>.jar ...`；
 * - 公开 API 契约（octant-api）不新增类型，工具实现不进入服务端内核 jar。
 */
plugins {
    java
}

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(21)
    }
}

dependencies {
    implementation(project(":octant-core"))
    implementation(project(":octant-api"))
    implementation("org.yaml:snakeyaml:2.2")

    testImplementation("org.junit.jupiter:junit-jupiter:5.12.2")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:1.12.2")
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.release = 21
}

tasks.named<Test>("test") {
    useJUnitPlatform()
    // CLI 集成测试需要读取仓库根的 examples/lint 夹具，不依赖测试执行时的相对工作目录。
    systemProperty("octant.examples", rootProject.layout.projectDirectory.dir("examples").asFile.absolutePath)
    testLogging {
        events("failed", "skipped")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
        showStandardStreams = false
    }
}

val coreJar = project(":octant-core").tasks.named<Jar>("jar")
val apiJar = project(":octant-api").tasks.named<Jar>("jar")

tasks.named<Jar>("jar") {
    archiveBaseName.set("octant-lint")
    manifest {
        attributes("Main-Class" to "cc.wecraft.octant.cli.OctantLint")
    }
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    dependsOn(coreJar, apiJar)
    from({ zipTree(coreJar.get().archiveFile.get().asFile) }) {
        include("cc/wecraft/octant/**/*.class")
        exclude("**/module-info.class")
    }
    from({ zipTree(apiJar.get().archiveFile.get().asFile) }) {
        include("cc/wecraft/octant/**/*.class")
        exclude("**/module-info.class")
    }
    from({
        configurations.runtimeClasspath.get()
            .filter { it.name.startsWith("snakeyaml-") }
            .map { zipTree(it) }
    }) {
        exclude("META-INF/MANIFEST.MF")
        exclude("**/module-info.class")
    }
}
