/*
 * octant-bench：纯 JVM 性能基准 harness。
 *
 * 约束：
 * - 不引入 JMH 等外部基准框架，只用 System.nanoTime() 做预热、自动校准与多轮采样；
 * - 不依赖 Bukkit / Paper / JDBC 驱动，不启动服务端、不访问网络，单 jar 直接运行；
 * - 复用 octant-core / octant-lint 的纯逻辑类，产物不进入服务端内核；
 * - 公开 API 契约（octant-api）不新增类型，基准实现不进入服务端内核 jar。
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
    implementation(project(":octant-lint"))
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
    // 基准与 CLI 集成测试需要读取仓库根的 examples/lint 夹具。
    systemProperty("octant.examples", rootProject.layout.projectDirectory.dir("examples").asFile.absolutePath)
    testLogging {
        events("failed", "skipped")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
        showStandardStreams = false
    }
}

/*
 * 不在这里提前取其他项目的 tasks：Gradle 9 的评估顺序不保证 octant-core 已先应用 java 插件。
 * 统一用字符串 dependsOn + 执行期闭包解析 Jar 任务，既延迟到所有项目评估完成，又不缓存旧路径。
 */
tasks.named<Jar>("jar") {
    archiveBaseName.set("octant-bench")
    manifest {
        attributes("Main-Class" to "cc.wecraft.octant.bench.OctantBench")
    }
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    dependsOn(":octant-core:jar", ":octant-api:jar", ":octant-lint:jar")
    from({
        val jar = project(":octant-core").tasks.getByName("jar") as Jar
        zipTree(jar.archiveFile.get().asFile)
    }) {
        include("cc/wecraft/octant/**/*.class")
        exclude("**/module-info.class")
    }
    from({
        val jar = project(":octant-api").tasks.getByName("jar") as Jar
        zipTree(jar.archiveFile.get().asFile)
    }) {
        include("cc/wecraft/octant/**/*.class")
        exclude("**/module-info.class")
    }
    // octant-lint 自身是 fat jar；这里只取 cli 包，core/api/snakeyaml 由上面的来源单独提供。
    from({
        val jar = project(":octant-lint").tasks.getByName("jar") as Jar
        zipTree(jar.archiveFile.get().asFile)
    }) {
        include("cc/wecraft/octant/cli/**/*.class")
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
