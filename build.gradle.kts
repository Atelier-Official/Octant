import java.io.File

/*
 * 根工程只负责统一坐标和版本；不应用 Java 插件，避免在根目录产出无意义 jar。
 * 子模块各自声明 toolchain，因为 1.21 线要 Java 21，26 线要 Java 25。
 */
plugins {
    base
}

/*
 * API 基线：用 javap 逐类导出 public 签名，供 apiSnapshot 生成、apiCheck 对比。
 * 只读 octant-api 的 classes 目录，不启动常驻进程；类数在百级，耗时可控。
 */
fun apiSnapshotText(classesDir: File): String {
    if (!classesDir.isDirectory) {
        return ""
    }
    val javap = File(System.getProperty("java.home"), "bin/javap.exe")
        .let { if (it.isFile) it else File(System.getProperty("java.home"), "bin/javap") }
    val names = classesDir.walkTopDown()
        .filter { file -> file.isFile && file.extension == "class" }
        .map { file ->
            file.relativeTo(classesDir).path
                .removeSuffix(".class")
                .replace(File.separatorChar, '.')
        }
        .filter { name -> name != "module-info" && !name.endsWith("package-info") }
        .sorted()
        .toList()
    val blocks = names.map { name ->
        val process = ProcessBuilder(javap.absolutePath, "-public", "-s", "-cp", classesDir.absolutePath, name)
            .redirectErrorStream(true)
            .start()
        val text = process.inputStream.bufferedReader(Charsets.UTF_8).use { reader -> reader.readText() }
        process.waitFor()
        text.lineSequence()
            .filterNot { line -> line.startsWith("Compiled from") }
            .joinToString("\n")
            .trim()
    }
    return blocks.joinToString("\n\n").trim() + "\n"
}

val apiClassesDir = project(":octant-api").layout.buildDirectory.dir("classes/java/main")

allprojects {
    group = "cc.wecraft"
    // 从 gradle.properties 读版本，避免根脚本、产物名和描述符三处各写一遍。
    version = providers.gradleProperty("octantVersion").get()

    // 依赖校验与固定（1.3.0 起）：
    // - 坐标：paper-api / spigot-api 全部写上游快照的时间戳版本号（见 gradle.properties），
    //   由 Gradle 的“唯一快照版本”解析从仓库的 -SNAPSHOT 目录取对应时间戳文件，不随上游新构建漂移；
    // - 校验：gradle/verification-metadata.xml 固化全部依赖（含上述三个时间戳构件）的 SHA-256，
    //   上游换包、缓存被篡改或来源不一致时构建在解析阶段直接失败；
    // - 状态为 integration 的构件（paper-api 的 Gradle 模块元数据标了 integration）按“可变模块”
    //   对待，这里把其缓存从默认 24 小时拉长到 365 天，避免周期性回源重查。
    // 升级快照：改 gradle.properties 后执行
    //   gradlew --refresh-dependencies --write-verification-metadata sha256 build
    configurations.configureEach {
        resolutionStrategy.cacheChangingModulesFor(365, java.util.concurrent.TimeUnit.DAYS)
    }
}

// 构建诊断用：输出当前版本，方便确认产物命名与 CI 参数一致。
tasks.register("printVersion") {
    doLast {
        println("Octant ${project.version}")
    }
}

/*
 * apiSnapshot：把 octant-api 当前 public 签名与 JVM 描述符写回 api-baseline/octant-api.txt。
 * 仅在确实要更新基线时手动运行；日常构建走 apiCheck，只比较不写基线。
 * 基线放在非 docs 路径，公开仓库同样携带，供外部贡献者与 CI 强制校验。
 */
val apiSnapshot by tasks.registering {
    group = "documentation"
    description = "生成 octant-api 的 public 签名基线 api-baseline/octant-api.txt"
    dependsOn(":octant-api:classes")
    val classes = apiClassesDir
    val baseline = layout.projectDirectory.file("api-baseline/octant-api.txt")
    outputs.file(baseline)
    outputs.upToDateWhen { false }
    doLast {
        val text = apiSnapshotText(classes.get().asFile)
        val file = baseline.asFile
        file.parentFile.mkdirs()
        file.writeText(text, Charsets.UTF_8)
        println("apiSnapshot: ${file.absolutePath}，${text.lines().size} 行")
    }
}

/*
 * apiCheck：构建末尾对比当前签名与基线，不一致直接失败，避免下游编译期/二进制契约被悄悄改掉。
 * 基线是仓库的一部分（api-baseline/octant-api.txt）；缺失即失败，禁止在 CI 里静默跳过。
 */
val apiCheck by tasks.registering {
    group = "verification"
    description = "对比 octant-api 的 public 签名与 api-baseline/octant-api.txt"
    dependsOn(":octant-api:classes")
    val classes = apiClassesDir
    val baseline = layout.projectDirectory.file("api-baseline/octant-api.txt")
    val current = layout.buildDirectory.file("api-snapshot-current.txt")
    doLast {
        val baselineFile = baseline.asFile
        if (!baselineFile.isFile) {
            throw GradleException("apiCheck: 缺少 API 基线 ${baselineFile.absolutePath}；请恢复基线，或确认变更后运行 gradlew apiSnapshot")
        }
        val text = apiSnapshotText(classes.get().asFile)
        val currentFile = current.get().asFile
        currentFile.parentFile.mkdirs()
        currentFile.writeText(text, Charsets.UTF_8)
        val expected = baselineFile.readText(Charsets.UTF_8).replace("\r\n", "\n")
        if (expected == text) {
            println("apiCheck: OK，公开签名与基线一致")
            return@doLast
        }
        val expectedLines = expected.lines()
        val actualLines = text.lines()
        val removed = expectedLines.filterNot { it in actualLines }
        val added = actualLines.filterNot { it in expectedLines }
        logger.error("apiCheck: octant-api 公开签名与基线不一致，确认变更后运行 gradlew apiSnapshot")
        removed.take(20).forEach { line -> logger.error("  - $line") }
        added.take(20).forEach { line -> logger.error("  + $line") }
        throw GradleException("公开签名已变更：- ${removed.size} 行 / + ${added.size} 行")
    }
}

/*
 * 发布收集：正式物收进 dist/<version>/，探针收进 dist/<version>/dev/。
 * 版本目录天然隔离旧构建；已发布的版本号不再原地重建，下一版改 gradle.properties 的 octantVersion。
 * 常规 build 结束后自动执行，避免产物散落在各模块 build/libs。
 */
val distDirectory = layout.projectDirectory.dir("dist").dir(project.version.toString())

val dist by tasks.registering(Copy::class) {
    group = "distribution"
    description = "收集发布产物到 dist/<version>（探针进 dev/）"

    dependsOn(
        ":octant-api:jar",
        ":octant-api:sourcesJar",
        ":octant-api:javadocJar",
        ":octant-core:octantJar",
        ":octant-core-26:octantJar",
        ":octant-lint:jar",
        ":octant-bench:jar",
        ":probe-alpha:jar",
        ":probe-beta:jar",
        ":octant-libs:octantLibsZip"
    )

    into(distDirectory)
    // 独立 API 构件：下游编译只允许依赖这一份，运行期由内核提供同一批类型。
    from(project(":octant-api").layout.buildDirectory.dir("libs")) {
        include("octant-api-${project.version}.jar")
        include("octant-api-${project.version}-sources.jar")
        include("octant-api-${project.version}-javadoc.jar")
    }
    from(project(":octant-core").layout.buildDirectory.dir("libs")) {
        include("Octant-${project.version}-mc1.21.jar")
    }
    from(project(":octant-core-26").layout.buildDirectory.dir("libs")) {
        include("Octant-${project.version}-mc26.jar")
    }
    from(project(":octant-libs").layout.buildDirectory.dir("libs")) {
        include("Octant-${project.version}-libs.zip")
        include("Octant-${project.version}-libs.zip.sha256")
    }
    // 纯 JVM 离线校验/模拟目标工具（单 jar，不启动服务端、不装进 plugins）。
    from(project(":octant-lint").layout.buildDirectory.dir("libs")) {
        include("octant-lint-${project.version}.jar")
    }
    // 纯 JVM 性能基准 harness（单 jar，不启动服务端、不装进 plugins）。
    from(project(":octant-bench").layout.buildDirectory.dir("libs")) {
        include("octant-bench-${project.version}.jar")
    }
    // 许可与第三方声明随发布物附带（不参与 SHA256SUMS，只对构件算哈希）。
    from(layout.projectDirectory.file("LICENSE"))
    from(layout.projectDirectory.file("NOTICE"))
    // 探针只进 dev/：不放在正式目录，避免服主把验收插件装进正式服。
    into("dev") {
        from(project(":probe-alpha").layout.buildDirectory.dir("libs")) {
            include("probe-alpha-${project.version}.jar")
        }
        from(project(":probe-beta").layout.buildDirectory.dir("libs")) {
            include("probe-beta-${project.version}.jar")
        }
    }

    // 说明文件每次生成，避免被 Copy 的增量判断跳过。
    outputs.upToDateWhen { false }

    doLast {
        val directory = distDirectory.asFile
        val rootJars = directory.listFiles { file -> file.isFile && file.extension in listOf("jar", "zip") }
            ?.sortedBy { it.name }
            .orEmpty()
            .map { file -> file to file.name }
        val devJars = java.io.File(directory, "dev")
            .listFiles { file -> file.isFile && file.extension == "jar" }
            ?.sortedBy { it.name }
            .orEmpty()
            .map { file -> file to "dev/${file.name}" }
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        val sums = (rootJars + devJars).joinToString("\n") { (file, relative) ->
            digest.reset()
            file.inputStream().use { input -> digest.update(input.readAllBytes()) }
            val hex = digest.digest().joinToString("") { byte -> "%02x".format(byte.toInt() and 0xFF) }
            "$hex  $relative"
        }
        java.io.File(directory, "SHA256SUMS.txt").writeText(sums + "\n", Charsets.UTF_8)
        java.io.File(directory, "选型说明.md").writeText(
            """
            # Octant ${project.version} 发布包

            正式物（根目录）：

            | 文件 | 用途 |
            | --- | --- |
            | `octant-api-${project.version}.jar` | 下游唯一允许编译依赖的公开契约，不打包进下游 |
            | `octant-api-${project.version}-sources.jar` | API 源码，供 IDE 跳转阅读 |
            | `octant-api-${project.version}-javadoc.jar` | API 的 Javadoc HTML，供离线查阅契约说明 |
            | `Octant-${project.version}-mc1.21.jar` | 1.21.x 服务端（Spigot / Paper），Java 21 |
            | `Octant-${project.version}-mc26.jar` | 26.x 服务端（Spigot / Paper），Java 25 |
            | `Octant-${project.version}-libs.zip` | 离线库包，断网服放到 `plugins/Octant/offline-libs.zip` |
            | `octant-lint-${project.version}.jar` | 纯 JVM 离线校验（lint）与模拟目标（simulate）工具，`java -jar` 直接运行，不启动服务端、不装进 `plugins` |
            | `octant-bench-${project.version}.jar` | 纯 JVM 性能基准 harness（11 用例，输出 JSON/文本），`java -jar` 直接运行，不启动服务端、不装进 `plugins`；数字只代表本机纯逻辑微基准 |

            开发与验收物（`dev/`，不要装到正式服）：

            | 文件 | 用途 |
            | --- | --- |
            | `dev/probe-alpha-${project.version}.jar` | 验收探针，仅测试环境使用 |
            | `dev/probe-beta-${project.version}.jar` | 下游契约探针，仅测试环境使用 |

            编译下游插件时优先写仓库坐标 `compileOnly("cc.wecraft:octant-api:${project.version}")`
            （发布到本机 `~/.m2` 或内网 Maven 仓库，见 `docs/09 §2.2`）；离线单文件场景可退回
            `compileOnly(files("libs/octant-api-${project.version}.jar"))`。
            `Octant-${project.version}-mc1.21.jar` / `mc26.jar` 只作为运行期前置，不要放进下游 jar。
            选型：服务端主版本 1.21 用 `mc1.21`，26.x 用 `mc26`；两个内核不要同时放进 `plugins`。
            `dev/` 下的探针只在 `.runtime-test` 使用，正式服不要安装。

            版本约定：一个版本号对应一次发布，发布后不再原地覆盖；开发期改动推进 `octantVersion`（见 `docs/09`）。


            ## 耐久边界（2026-12-03）

            - `DataStore.flush()` 只等待本数据域已提交的写；`DataService.flush()` 仍是全库屏障，关服/重载继续走它。
            - 每个仓储的缓存默认上限 1024 条（`modules/data.yml` 的 `cache.max-entries`，`0` 不限）；超限按访问顺序 LRU 淘汰，仍有排队写操作的条目不会被淘汰，`/probe data` 输出 `cache=[max=..., domain/repo=...]`，离线门禁 `tools/verify-data-cache.py` 为 `OK (20 checks)`（含 `thread-check: off|warn|strict` 4 项主线程断言用例）。
            - 1.3.0 起 data 仓储线程契约：`Repository` / `PlayerDataStore` / `DataStore` 非线程安全，只允许主服务器线程调用；`SimpleRepository` / `SimpleDataStore` / `SimpleDataService.store` 公共入口带主线程断言，`modules/data.yml` 的 `thread-check` 默认 `warn`（同一仓储只告警一次），可设 `strict` 抛 `IllegalStateException` 或 `off`；`DataService.flush()` / `DataStore.flush()` 任意线程可用。
            - `IdempotencyService.purge(scope, doneRetentionMillis)` 清理过期 `CLAIMED` 与超期 `DONE`；`modules/tx.yml` 默认 `done-retention: 7d`、`purge-interval: 1h`，`TxModule` 启动与周期清理。
            - `modules/tx.yml` 的 `ledger.journal.mode` 默认 `sync`；`async` 把快照写放入单线程 `Octant-Tx-Journal`，查询与关服前 flush。async 降低主线程整包 YAML 序列化与 I/O，但进程在队列清空前被强杀会丢失最近快照，不能当成默认耐久模式。
            - Paper 1.21.11 实测 `/probe data` 输出 `Data domain flush: OK`，`/probe tx` 输出 `passed=true, idem-purge=true, journal-store=sync=true, async=true`；async 下 `/probe tx-real` 输出 `open=true, journal=true, rollback=true, cleaned=true`，`tools/verify-tx-journal.py` 为 `OK (5 checks)`；Spigot 1.21.11 async `tx-real` 与 Paper 26.3 / Spigot 26.3 sync `/probe tx` 已复验，`tools/verify-tx-journal-cross.py` 为 `OK (6 checks)`。

            ## 通用工具类（2026-12-05）

            - `api.util`：`Times`（时长解析/格式化/tick）、`Numbers`（裁剪/紧凑显示/百分比/罗马数字）、`Rolls`（概率/区间/权重）、`Strings`（首个非空值/码点截断/补齐/大小写）、`Locations`（方块键/区块键/距离）、`Players`（在线查找/球形半径查找）、`Entities`（实体范围/存活/血量）、`Blocks`（空气/液体/固体/可穿过/中心/相对方块）、`Materials`（材质解析/分类/最大堆叠）、`Sounds`（字符串键音效播放/停止）、`Shapes`（盒/球/柱/环/胶囊/锥判定与线/环采样）、`Chunks`（区块坐标/加载判断、区块中心、最高点与落地、世界边界裁剪、最近已加载区块）、`Particles`（世界/单玩家粒子分发）、`Targets`（按形状选目标：球/锥/线/盒/柱/环收集、最近目标、按距离排序、截断与排除谓词）、`Vectors`（两点方向/朝向/压平/绕 Y 旋转/夹角/插值/夹长/位移/朝向角）、`Sight`（射线投射、首个遮挡方块、两点视线判定、实体射线 `firstEntity`）、`Persistent`（PDC 六种标量读写/存在/删除/键集合/清空/跨容器复制）、`Effects`（药水效果字符串键解析、只升不降的叠加施加、清理与查询）、`Keys`（`NamespacedKey` 缓存工厂/`minecraft:` 快捷/文本解析）。
            - `api.item`：`ItemStacks`（空值/数量/克隆/PDC 字符串标签）、`ItemBuilder`（名称/lore/附魔/标志/模型数据/`item_model`/PDC 链式构建；1.3.0 新增 `itemModel(String|NamespacedKey)`，严格解析 `<namespace>:<path>`，非法 key 抛 `IllegalArgumentException`，运行期缺 `ItemMeta#setItemModel` 抛 `IllegalStateException`）、`Inventories`（玩家主存储区统计/扣除/空位/发放并掉落）。`Inventories` 不含盔甲/副手；按 `ItemRef` 扣装备仍用 `ItemService.take`。
            - 离线门禁 `tools/verify-util.py` 为 `util: OK (55 checks)`；Paper 1.21.11 / 26.3 部署后 `/probe util` 均为 `passed=true, …, itemBuilder=true, itemModel=true, inventories=true, counted=15, removed=12, remaining=3, free=7`。
            - 详细语义、示例与限制见 `docs/40-通用工具类.md`。

            ## 已验证服务端（O11）

            - 1.21.x：Spigot 1.21.11（基线）、Paper 1.21.11、Purpur 1.21.11。
            - 26.x：Spigot 26.3（基线）、Paper 26.3、Purpur 26.1.2 / 26.3。
            - 五个衍生端 `probe-downstream` 均为 `passed=true`；具体 build、日志与限制见 `docs/38-衍生端验证矩阵.md`。

            ## 数据后端（MySQL）

            - `mc1.21` 与 `mc26` 两条线均已在 Paper/Spigot 实机验证 MySQL 8.0：1.21.11 用 Java 21，26.3 用 Java 25.0.2；具体哈希见同目录 `SHA256SUMS.txt`。
            - 两端均以仅有库级权限的 `octant_limited` 账号读写已有库，输出 `Data storage ready: mysql ...`、`Data probe: previous=one, found=one, list=2, deleted=true, afterDelete=<missing>`、`Octant ready: 14 module(s)`；Spigot 两侧均由 `plugin.yml` 下载 `mysql-connector-j-9.1.0.jar`。
            - 1.21.11 日志 `mysql-21-paper-final.log`、`mysql-21-spigot-final.log`；26.3 日志 `mysql-26-paper-upgrade.log`、`mysql-26-spigot-final.log`；`tools/verify-data-mysql.py` 各输出 `OK (1 log)`。
            - 26.3 Paper 测试保留 1.1.x 的单条 `libraries.yml`：loader 会提示缺失条目并在内存中补入 `mysql-driver`，再下载驱动，不需要服主手工改文件；外部配置本身不被改写。
            - 边界：MariaDB、TLS、连接池高并发、断线恢复与多实例并发建表仍未压测；这些不影响当前 1.21.11 / 26.3 的基础读写结论。

            ## 原生属性在线验证（O6）

            - `probe-alpha` 的 `/probe attribute` 在 Paper 1.21.11 与 Purpur 1.21.11 用真实离线登录客户端完成在线 `apply` → 同来源替换 → `remove` 数值闭环，并注入第三方 modifier 验证 `foreignModifiers` 可见与清理。
            - 两端均输出 `applyAllowed=true, applyOffline=PLAYER_OFFLINE, base=20.0, applied=true@21.0, replaced=true@22.0, foreign=true/true@23.0, removed=true@20.0, ok=true`；`tools/verify-attribute-online.py` 输出 `OK (2 logs)`。
            - 26.x 在线客户端与跨重启来源记录仍未覆盖；直接注入第三方 modifier 仅用于探针，不属于下游安全子集。

            ## 属性句柄复用（O6，A18）

            - `SimpleAttributeService` 在同一服务实例内按属性缓存 `AttributeHandle`，同一属性重复 `find` 返回同一句柄；`foreignModifiers` 的自身来源记录在本次运行期内连续。
            - Paper/Purpur 1.21.11 在线日志新增 `Attribute reread: clean=true`；`tools/verify-attribute-online.py` 仍输出 `OK (2 logs)`，并同时校验同日志 `probe-downstream passed=true`。
            - Paper/Purpur 26.3 硬门禁不变；跨重启来源持久化仍由下游自行负责。

            ## 平台能力位（O12）

            - `PlatformProfile.capabilities()` / `supports(PlatformCapability)` / `capabilityFingerprint()`。
            - 1.21.11 与 26.1.2：`core=true`、`attribute_apply=true`、`item_model=true`、`native_dialog=false`、`display_interpolation=false`。
            - 26.2 / 26.3 compat：`core=true`、`attribute_apply=false`、`item_model=true`（按 `ItemMeta#setItemModel(NamespacedKey)` 方法存在性发布，不受 compat 影响）、两个预留位仍为 false。
            - 下游必须按平台位降级，不能只看 `PLATFORM_V26` 或 `compatible()`；细节见 `docs/39-平台能力位.md`。

            ## Scoria 前置反馈（1.3.0，S1–S5）

            - `MenuIcon` 扩为 7 分量 record `(material, name, lore, amount, glow, itemModel, customModelData)`，保留 5 参兼容构造；`SimpleMenuService.item(...)` 写入 `item_model` 与 `custom_model_data`，非法模型/缺少 `setItemModel` 时同一图标只告警一次并回退材质，不丢 `custom_model_data`。
            - `ItemBuilder.itemModel(String|NamespacedKey)`：严格解析 `<namespace>:<path>`，非法 key 抛 `IllegalArgumentException`，运行期缺方法抛 `IllegalStateException`；`PlatformCapability` 新增 `ITEM_MODEL("item_model")`，四端 `capabilityFingerprint` 含 `item_model=true`。
            - 数据仓储线程模型：`Repository` / `PlayerDataStore` / `DataStore` 非线程安全，只允许主服务器线程调用；`SimpleRepository` 等公共入口带主线程断言，`modules/data.yml` 新增 `thread-check: warn|strict|off`（默认 `warn`），`DataService.flush()` / `DataStore.flush()` 任意线程可用。
            - 兼容门禁：`apiCheck` 仅新增 `MenuIcon` 组件/方法、`ItemBuilder` 方法与枚举常量；`examples/downstream-sample` 同时编译旧 5 参与新 7 参/`withModel` 调用；`javap` 断言旧五参构造描述符存在。
            - 门禁：`tools/verify-data-cache.py` 输出 `OK (20 checks)`；`tools/verify-menu-model.py` 校验四端 `UI model probe` + `Util probe itemModel=true` + warning 去重 + `Data thread-check: warn`；`tools/verify-platform-capabilities.py` 校验 `item_model=true`。
            - 根 `libs/` 与 `dist/1.3.0/` 同步提供 `octant-api-1.3.0.jar`、`-sources.jar`、`-javadoc.jar`、`Octant-1.3.0-mc1.21.jar`、`Octant-1.3.0-mc26.jar` 与 `SHA256SUMS.txt`；下游编译只允许依赖 `octant-api-*.jar`。

            ## 属性写入硬门禁（O12）

            - `SimpleAttributeService.apply` 在 `ATTRIBUTE_APPLY=false` 时抛 `AttributeException.Reason.ATTRIBUTE_APPLY_DISABLED`；`remove` 仍允许清理旧来源。
            - Paper/Purpur 26.3 输出 `applyAllowed=false, applyOffline=ATTRIBUTE_APPLY_DISABLED, online=none`；`tools/verify-attribute-apply-gate.py` 输出 `OK (2 logs)`。
            - Paper/Purpur 1.21.11 在线复跑输出 `applyAllowed=true, applyOffline=PLAYER_OFFLINE, ok=true`；`tools/verify-attribute-online.py` 输出 `OK (2 logs)`。
            - 硬门禁后 `:compat-sample:compatCheck --rerun-tasks` 从零重编通过（class major 65/69）。
            - 26.x 在线客户端仍未覆盖；硬门禁只拦 `apply`，不能把 26.3 描述成完全禁止属性写入。
            """.trimIndent() + "\n",
            Charsets.UTF_8
        )
        println("dist: ${directory.absolutePath}")
    }
}

/*
 * libs/：给下游仓库直接引用的稳定位置。1.3.0 起与 dist/<ver>/ 同步提供 API 三件、
 * 两个内核 jar 与 SHA256SUMS.txt，方便下游 vendoring 与校验；下游编译仍只允许依赖
 * octant-api-*.jar，内核 jar 只作运行期前置，不得打进下游 jar。
 */
val apiLibsDirectory = layout.projectDirectory.dir("libs")

val publishApiLibs by tasks.registering(Copy::class) {
    group = "distribution"
    description = "把 octant-api 三件、内核 jar 与 SHA256SUMS.txt 同步到根 libs/"

    dependsOn(
        ":octant-api:jar",
        ":octant-api:sourcesJar",
        ":octant-api:javadocJar",
        ":octant-core:octantJar",
        ":octant-core-26:octantJar"
    )
    into(apiLibsDirectory)
    from(project(":octant-api").layout.buildDirectory.dir("libs")) {
        include("octant-api-${project.version}.jar")
        include("octant-api-${project.version}-sources.jar")
        include("octant-api-${project.version}-javadoc.jar")
    }
    from(project(":octant-core").layout.buildDirectory.dir("libs")) {
        include("Octant-${project.version}-mc1.21.jar")
    }
    from(project(":octant-core-26").layout.buildDirectory.dir("libs")) {
        include("Octant-${project.version}-mc26.jar")
    }
    outputs.upToDateWhen { false }

    doLast {
        val directory = apiLibsDirectory.asFile
        val required = listOf(
            "octant-api-${project.version}.jar",
            "octant-api-${project.version}-sources.jar",
            "octant-api-${project.version}-javadoc.jar",
            "Octant-${project.version}-mc1.21.jar",
            "Octant-${project.version}-mc26.jar"
        )
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        val sums = required.joinToString("\n") { name ->
            val file = java.io.File(directory, name)
            require(file.isFile) { "publishApiLibs: missing ${file.absolutePath}" }
            digest.reset()
            file.inputStream().use { input -> digest.update(input.readAllBytes()) }
            val hex = digest.digest().joinToString("") { byte -> "%02x".format(byte.toInt() and 0xFF) }
            "$hex  $name"
        }
        java.io.File(directory, "SHA256SUMS.txt").writeText(sums + "\n", Charsets.UTF_8)
        println("api libs: ${directory.absolutePath}")
    }
}

tasks.named("build") {
    finalizedBy(dist)
    finalizedBy(apiCheck)
    finalizedBy(publishApiLibs)
}
