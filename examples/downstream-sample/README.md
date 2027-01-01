# examples/downstream-sample：下游接入最小可运行样例

面向下游插件开发者的 **starter 模板**：只靠仓库坐标 `cc.wecraft:octant-api:<ver>` 编译，
**不引用根工程**（不在根 `settings.gradle.kts` 的 `include` 里），不引用 `files("libs/...")`
本地 jar，也不 shade Octant、Bukkit 或 Adventure。

它同时证明一条完整接入链：仓库坐标编译 → 打出可安装 jar → 同时携带 Paper 与 Spigot 描述符 →
在 Paper/Spigot × 1.21.11/26.3 四端真实加载 → 启动期版本门禁/能力位/菜单模型读回契约通过。

## 快速开始（在仓库根目录）

```powershell
# 1) 发布 octant-api 到根 ./repo（已有可复用）
.\gradlew.bat :octant-api:publishAllPublicationsToProjectRepoRepository

# 2) 用仓库坐标编译、打包样例（独立 Gradle 构建）
.\gradlew.bat -p examples/downstream-sample clean jar --offline

# 3) 静态契约 + jar 门禁、负样本自测
python tools/verify-downstream-sample.py
python tools/verify-downstream-sample.py --self-test

# 4) 可选：四端真实服务端加载演练与日志门禁
python tools/run-downstream-sample-drill.py --out .runtime-test/downstream-sample-drill
python tools/verify-downstream-sample.py `
  --logs .runtime-test/downstream-sample-drill/logs/paper-1.21.11.log `
         .runtime-test/downstream-sample-drill/logs/paper-26.3.log `
         .runtime-test/downstream-sample-drill/logs/spigot-1.21.11.log `
         .runtime-test/downstream-sample-drill/logs/spigot-26.3.log `
  --expected 4
```

使用 `--offline` 的前提是本机 Gradle 缓存与 `repo/` 已有依赖；没有缓存时去掉 `--offline`。
只跑过 `.\gradlew.bat :octant-api:publishToMavenLocal` 也可以：样例仓库顺序是
`../../repo` → `mavenLocal()` → Maven Central → PaperMC → Spigot。

## 产物与安装

`build/libs/OctantDownstreamSample-1.4.0.jar` 只包含三样东西：样例类、`plugin.yml`、`paper-plugin.yml`。

- Paper：`paper-plugin.yml` 声明 `Octant` 先加载且 `join-classpath: true`。
- Spigot：`plugin.yml` 声明 `depend: [Octant]`。
- 服务端按版本装 `Octant-1.4.0-mc1.21.jar` 或 `Octant-1.4.0-mc26.jar`，把样例 jar 放进
  `plugins/`；启动后日志应出现 `Downstream sample: passed=true, ...` 与
  `[OctantDownstreamSample] Enabling OctantDownstreamSample v1.4.0`。

样例 jar 不进入 `dist/`，只作为模板与门禁对象。

## 文件

| 文件 | 作用 |
| --- | --- |
| `settings.gradle.kts` | 独立构建仓库声明：先 `../../repo` 再 `mavenLocal()`、Maven Central、PaperMC、Spigot |
| `build.gradle.kts` | 只写 `compileOnly("cc.wecraft:octant-api:1.4.0")` 与 Spigot API/Adventure；展开两份描述符的 `${version}` 并固定 jar 名 |
| `src/main/resources/plugin.yml` | Spigot 描述符：`depend: [Octant]`，不带 `libraries:` |
| `src/main/resources/paper-plugin.yml` | Paper 描述符：`Octant` 依赖 `load: BEFORE` / `required: true` / `join-classpath: true` |
| `src/main/java/cc/wecraft/sample/DownstreamSamplePlugin.java` | 可复制模板：`Octant.isInstalled()`、`ApiVersion` 门禁、能力位查询、`ItemRef`/`StatKey`/冷却、旧 5 参与新 7 参 `MenuIcon` 双构造、模型 meta 读回、可被日志门禁复核的 `Downstream sample: passed=true` |
| `README.md`（本文件） | 接入与复现命令 |

## 改编成自己的插件

1. 把 `settings.gradle.kts` 里的 `octantRepo` 改成实际内网/本地仓库；把 `build.gradle.kts` 的版本改成自己的坐标。
2. 改 `plugin.yml`/`paper-plugin.yml` 的 `name`、`main`，把 Java 包名与类名改成自己的插件入口。
3. 保留启动门禁（`ApiVersion.parse(...).isAtLeast(ApiVersion.of(1, 3, 0))`）、能力位查询与
   `Downstream sample: passed=true` 这类可观测完成标记；按需增减 `MenuIcon` 契约夹具。
4. 只依赖 `cc.wecraft.octant.api.*`；不要把 Octant/Adventure/Spigot 类 shade 进自己的 jar。

## 说明

- `octant-api` 对 `spigot-api` 与 Adventure 是 `compileOnly`，**不进它的 POM**；下游需按自己的服务端版本自行声明这两个 `compileOnly`。
- `spigot-api` 写的是上游快照的具体构建（`1.21.11-R0.1-20251231.154832-9`，与根工程 `gradle.properties` 的 `spigotApi121` 一致），Gradle 会映射到 Spigot 仓库 `-SNAPSHOT` 目录里的同名时间戳文件。
- 样例启动时如果 Octant 未安装或 API 低于 1.3.0，会打印 `Downstream sample: passed=false, reason=...` 并禁用自身；ITEM 模块关闭时打印 `itemReady=false` 但正常启用（可选模块降级）。
- 更完整的下游接入检查表见 `docs/06 第七节`、构建发布说明见 `docs/09 第七节`，本轮定位与交付边界见 `docs/55-下游快速接入与定位校准.md`。
