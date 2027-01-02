<div align="center">
  <img src="assets/banner.svg" alt="Octant 诸天承典 — Minecraft 服务端插件开发框架" width="100%" />
</div>

<p align="center">
  <img src="https://img.shields.io/badge/Version-1.4.0-3DA639?style=flat-square" alt="Version 1.4.0" />
  <img src="https://img.shields.io/badge/Java-21%20%7C%2025-3B82F6?style=flat-square" alt="Java 21 | 25" />
  <img src="https://img.shields.io/badge/Paper%20%7C%20Spigot-1.21.11%20%7C%2026.3-4CAF50?style=flat-square" alt="Paper | Spigot 1.21.11 | 26.3" />
  <img src="https://img.shields.io/badge/Modules-17-A855F7?style=flat-square" alt="17 Modules" />
  <img src="https://img.shields.io/badge/Tests-634-3DDC97?style=flat-square" alt="634 Tests" />
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-MIT-3DA639?style=flat-square" alt="MIT License" /></a>
</p>

<p align="center">
  <strong>Octant（诸天承典）</strong> 是一个面向下游插件开发者的 Paper / Spigot 模块化服务端插件框架（SDK）。<br />
  把模块生命周期、配置与数据、技能编排、物品与属性、事务与读条、界面与展示、<br />
  数据包与资源包、受限表达式与动画时间线，收进一套统一 API 与 17 个可独立启停的模块。<br />
  下游插件只写自己的业务内容，底层交给 Octant。
</p>

<p align="center">
  <a href="https://github.com/Atelier-Official/Octant">GitHub 仓库</a> ·
  <a href="https://github.com/Atelier-Official/Octant/issues">问题反馈</a> ·
  <a href="https://github.com/orgs/Atelier-Official/discussions">工坊讨论区</a> ·
  <a href="https://github.com/Atelier-Official">Atelier-Official</a> ·
  <a href="LICENSE">MIT 许可</a>
</p>

> **开源说明**：Octant 以 [MIT License](LICENSE) 开源（Copyright © 2026 Atelier-Official），欢迎服主、插件开发者与贡献者自由使用、修改和分发。项目不内置职业 / 技能 / 配方内容，也不生产正式美术或音效；`examples/reference-pack` 仅作示例与集成夹具。

---

## 特性

- **模块化内核**：17 个模块共享统一的生命周期、服务注册、能力位与事件总线；必装模块只有 `kernel` / `config` / `data`，其余按需启停，关闭任意可选模块不影响其他模块与下游插件启动。
- **单源双线**：同一份公共源码同时构建 1.21.x（`mc1.21` / JDK 21）与 26.x（`mc26` / JDK 25）两条版本线，公共代码基于 Bukkit/Spigot API，Paper 提供增强路径。
- **声明式技能管线**：`action` 内置 24 个阶段与 16 类触发器，支持 `require` 条件门槛、`condition` 条件分支、`set-var` 局部变量，以及 `timeline` 非循环时间线逐帧驱动粒子预设参数并在指定 tick 播放音效提示；支持自定义阶段与触发器。
- **完整内容生产链**：物品源 provider、属性系统、配方与炼制会话、事务账本与幂等、读条会话、菜单与展示实体、文本渲染、数据包与资源包生成、视觉资产校验与预览、服务端动画时间线、粒子预设与服务端演出绑定。
- **面向下游的稳定契约**：`octant-api` 独立成模块（`cc.wecraft:octant-api:1.4.0`），提供 `sources` / `javadoc` 构件；`ApiVersion` 版本门禁与 `PlatformCapability` 能力位方便下游做兼容降级；1.4.0 未新增或破坏公开 API，继续兼容 1.3.0 下游二进制契约。
- **可运维、可恢复**：内置 `/octant doctor`、`/octant dump`、`/octant flush`、`/octant preflight`；`data` 写入按批合并事务落盘（SQLite / MySQL），并随仓库提供冷备/校验/还原工具 `tools/octant-backup.py`。
- **离线校验与模拟**：独立纯 JVM 工具 `octant-lint`（`java -jar`，不启动服务端）支持配置、技能、时间线、配方与资源包校验，并可在虚拟目标池上近似执行技能、输出 JSON 报告，适合接入内容 CI。
- **纯 JVM 性能基准**：独立工具 `octant-bench` 覆盖 11 条纯逻辑路径，输出固定 schema 的 JSON/文本报告；只代表纯逻辑微基准，不等同真实服务端 TPS/MSPT 承诺。
- **真实服务端验证**：仓库包含 Paper / Spigot × 1.21.11 / 26.3 四端探针、可安装下游 starter、三职业示例内容包，以及持久化、备份、性能基线门禁脚本。

## 模块一览

| 模块 | 职责 | 状态 |
| --- | --- | --- |
| `kernel` | 生命周期、模块注册、能力位、事件总线、调度器、命令注册 | stable |
| `config` | YAML 配置加载、校验、迁移与热重载快照 | stable |
| `data` | 数据域、Repository、缓存、异步写队列；SQLite / MySQL 后端 | stable |
| `text` | MiniMessage 兼容子集解析、模板渲染、上下文隔离与降级 | stable |
| `action` | 技能管线：编译器、24 个内置阶段、16 类触发器、自定义扩展 | stable |
| `item` | 原版及 10 个厂商物品源统一引用、识别与发放回执 | stable |
| `datapack` | 数据包生成、校验、暂存、静态安装与 opt-in 运行时刷新 | stable |
| `resourcepack` | 资源包 ZIP、`item_model` / `custom_model_data`、资产校验与 HTML 预览 | stable |
| `stat` | 属性定义、固定值/百分比修饰符、持久化、变更信号与贡献者 | stable |
| `ui` | 字符矩阵菜单、会话、点击节流、聊天输入与分页切片 | stable（基础版） |
| `craft` | 配方册、一次性报价、炼制会话、品质、journal 回滚与工位事件 | beta |
| `economy` | Vault / PlayerPoints 经济门面、优先级选择与无后端降级 | beta |
| `tx` | 账本、票据、跨重启幂等、提交行级释放台账与 journal 落盘 | beta |
| `work` | 主线程读条会话、串行键互斥、取消与跨重启恢复 | beta |
| `display` | 文本/物品展示实体的创建、过期回收与关闭清理 | beta |
| `script` | 受限表达式引擎、白名单变量、安全限额与编译缓存 | beta |
| `animation` | 服务端关键帧时间线、缓动/冲突/限额，粒子预设库与 `action.particle` / `action.timeline` 对接 | beta |

## 支持环境

| 服务端 | 内核构件 | Java | 状态 |
| --- | --- | --- | --- |
| Paper 1.21.11 | `Octant-1.4.0-mc1.21.jar` | 21 | 已验证 |
| Spigot 1.21.11 | `Octant-1.4.0-mc1.21.jar` | 21 | 已验证 |
| Paper 26.3 | `Octant-1.4.0-mc26.jar` | 25 | 已验证 |
| Spigot 26.3 | `Octant-1.4.0-mc26.jar` | 25 | 已验证 |
| Purpur 1.21.11 / 26.1.2 / 26.3 | 按 Paper 衍生选线 | 同上 | 1.2.0 历史验证，1.4.0 未复验 |
| Paper/Spigot 26.1.x / 26.2.x | 按 26 线 | 25 | 1.4.0 未单独复验，请先自测 |
| Folia | — | — | 不支持（启动期拒绝） |
| 1.20.x 及更老 | — | — | 不支持 |

> 同一台服务器只放一个内核 jar，按服务端主版本选线：`1.21.x` 使用 `mc1.21`，`26.x` 使用 `mc26`。表中“已验证”对应 v1.4.0：四端完成参考包 7 技能/24 阶段真实加载与真实玩家 `Animation`/`timeline`（含音效提示）运行探针。1.4.0 未重采 30 分钟长稳，性能结论沿用 1.3.0 四端归档（`tools/perf-baseline`）；Release 资产的 Sigstore 签名包由发布工作流生成。

## 快速开始

### 服主安装速查（v1.4.0）

| 你的场景 | 需要下载 | 放到哪里 / 说明 |
| --- | --- | --- |
| Paper / Spigot 1.21.x 服（Java 21） | `Octant-1.4.0-mc1.21.jar` | 放入 `plugins/`；与 `mc26` **二选一** |
| Paper / Spigot 26.x 服（Java 25） | `Octant-1.4.0-mc26.jar` | 放入 `plugins/`；与 `mc1.21` **二选一** |
| 断网 / 离线服务器 | 另加 `Octant-1.4.0-libs.zip` | 放到 `plugins/Octant/offline-libs.zip`；可联网环境由服务端按需加载依赖 |
| 开发下游插件 | `octant-api-1.4.0.jar`（及 `-sources` / `-javadoc`） | 仅 `compileOnly` 依赖 API；内核由服务端运行期提供 |
| 校验发行物 | `SHA256SUMS.txt`、`Octant-1.4.0-sbom.cdx.json`、`.sigstore.json` | 按下方命令校验哈希、SBOM 与无密钥签名 |

`octant-lint` / `octant-bench` 是纯 JVM 工具，用 `java -jar` 运行，**不要**放进 `plugins/`；`dev/` 探针只用于验收环境，Release 不附带。

### 直接使用（v1.4.0）

仓库 [`dist/1.4.0/`](dist/1.4.0) 目录与 [GitHub Release v1.4.0](https://github.com/Atelier-Official/Octant/releases/tag/v1.4.0) 提供正式预构建产物、校验清单、SBOM、LICENSE 与 NOTICE；v1.3.0 作为上一版本保持冻结，公开 API 从 1.3.0 到 1.4.0 零变化：

- `Octant-1.4.0-mc1.21.jar` / `Octant-1.4.0-mc26.jar`：安装到服务端 `plugins/` 的内核构件（按服务端版本**二选一**）
- `octant-api-1.4.0.jar`（及 `-sources` / `-javadoc`）：供下游插件编译使用，根 [`libs/`](libs) 目录同步提供
- `Octant-1.4.0-libs.zip`：离线依赖库包（SQLite JDBC / MySQL Connector/J 及 `manifest.yml`），断网服可放到 `plugins/Octant/offline-libs.zip`
- `octant-lint-1.4.0.jar` / `octant-bench-1.4.0.jar`：纯 JVM 工具，`java -jar` 运行，不装进 `plugins/`
- `SHA256SUMS.txt`：正式发布物 SHA-256 清单；`dev/`：验收探针（仅仓库保留，**不要安装到正式服**，Release 不附带）

1. 将对应版本线的内核 jar 放入服务端 `plugins/` 目录。
2. 启动服务端，首次启动会生成 `plugins/Octant/octant.yml`、`modules/*.yml` 等配置。
3. 日志出现 `Octant ready: N module(s)` 表示框架就绪。
4. 在控制台或 OP 账号执行 `/octant status` 与 `/octant doctor`，确认 `verdict=PASS` 后按需启用模块。

### 校验发布物与签名

从 Release 下载全部资产后，在资产所在目录做完整性与签名校验：

```bash
# 1) 核对 8 个正式构件 SHA-256（SBOM、LICENSE/NOTICE 与签名包不在清单内）
sha256sum -c SHA256SUMS.txt

# 2) 用 cosign 验证 Sigstore 无密钥签名（GitHub Actions OIDC 签发）
cosign verify-blob --bundle SHA256SUMS.txt.sigstore.json \
  --certificate-identity "https://github.com/Atelier-Official/Octant/.github/workflows/release-sign.yml@refs/tags/v1.4.0" \
  --certificate-oidc-issuer "https://token.actions.githubusercontent.com" \
  SHA256SUMS.txt
```

`Octant-1.4.0-sbom.cdx.json.sigstore.json` 用同样方式验证，只需替换 `--bundle` 与末尾文件名。v1.4.0 的签名包由 Release 发布触发的 `release: published` 工作流生成，证书身份为 `...@refs/tags/v1.4.0`；历史 v1.3.0 的签名包经 `workflow_dispatch` 生成，证书身份为 `...@refs/heads/main`（按所验证版本替换 tag）。

SBOM 遵循 CycloneDX 1.5。克隆仓库后，可在仓库根目录用随仓库提供的官方 JSON Schema 与脚本做离线校验（需要 `python -m pip install jsonschema`；`--sbom` 指向下载的 SBOM 文件）：

```bash
python tools/verify-sbom-schema.py --sbom /path/to/Octant-1.4.0-sbom.cdx.json
```

### 从源码构建

需要 JDK 21 与 JDK 25。若本机 JDK 路径与 `gradle.properties` 中的默认路径不同，请先调整 `org.gradle.java.installations.paths` 或设置对应环境变量（例如 `JAVA_HOME`）。

```bash
# Linux / macOS
./gradlew build --console=plain

# Windows
.\gradlew.bat build --console=plain
```

构建结束后产物自动收集到 `dist/<当前版本号>/`（由 `gradle.properties` 的 `octantVersion` 决定，例如 `dist/1.4.0/`）；下游 starter 的构建方式：

```bash
./gradlew :octant-api:publishAllPublicationsToProjectRepoRepository   # 发布 API 到 ./repo（本地 Maven 坐标仓库）
./gradlew -p examples/downstream-sample clean jar                     # 构建可安装的下游 starter
```

> 公开仓库出于保持展示清爽的考虑只保留根 README；内部设计/验收文档由维护者在开发仓库单独维护，不在本仓库分发。

### 下游插件接入

在 `settings.gradle.kts` / `build.gradle.kts` 中将本仓库发布的 `repo/` 加入 Maven 仓库，然后依赖公开 API：

```kotlin
repositories {
    maven { url = uri("file:///path/to/Octant/repo") } // 或已部署的内部 Maven 仓库
}

dependencies {
    compileOnly("cc.wecraft:octant-api:1.4.0")
}
```

也可以直接使用仓库 `libs/octant-api-1.4.0.jar`（及其 sources/javadoc）：

```kotlin
dependencies {
    compileOnly(files("libs/octant-api-1.4.0.jar"))
}
```

- 只 import `cc.wecraft.octant.api.*`，不要反射内部实现类；运行期内核与 API 版本线须一致。
- 使用 `ApiVersion.parse(version).isAtLeast(ApiVersion.of(1, 3, 0))` 做启动期版本门禁，用 `PlatformCapability` 做能力降级（1.4.0 未新增或移除公开 API）。
- 完整可复制模板见 [`examples/downstream-sample`](examples/downstream-sample)：同一个 jar 同时携带 Spigot `plugin.yml`（`depend: [Octant]`）与 Paper `paper-plugin.yml`（`join-classpath: true`），可按需修改命名空间后使用。

### 离线校验与模拟（`octant-lint`）

修改 `plugins/Octant` 下的配置、技能或时间线前，可不开服直接检查与模拟：

```bash
python tools/octant-lint.py lint plugins/Octant --strict
python tools/octant-lint.py lint examples/reference-pack --strict
python tools/octant-lint.py simulate --root plugins/Octant --skill <namespace>/<key> --json
```

`lint` 支持 `--json` 与退出码 0/1/2，可直接接入 CI；`simulate` 只做近似执行，不替代真实服务端验证。

### 备份与持久化预检

冷备由显式命令触发（先停服；工具会拒绝仍可连接的端口、非零 WAL 与源根重叠），不自动重启或上传云端：

```bash
python tools/octant-backup.py backup --server-dir . --label manual
python tools/octant-backup.py verify backups/octant/<备份名>
python tools/octant-backup.py restore backups/octant/<备份名> --server-dir .           # 默认 DRY-RUN
python tools/octant-backup.py restore backups/octant/<备份名> --server-dir . --apply   # 校验后原子还原
```

服务端内 `/octant preflight` 只读检查数据目录可写性、磁盘余量、SQLite WAL 残留与最近备份新鲜度；MySQL 可选 `--mysqldump` 逻辑导出，密码通过 `MYSQL_PWD` 环境变量传递。完整参数见 `python tools/octant-backup.py --help`。

### 性能基准（`octant-bench`）

```bash
python tools/octant-bench.py --root examples/lint/clean --json --warmup 2 --rounds 7
python tools/verify-bench.py
```

`octant-bench` 覆盖 11 条纯 JVM 用例并输出固定字段 JSON/文本报告；数字只代表本机纯逻辑微基准，**不构成真实服务端性能承诺**。

### 示例内容包

[`examples/reference-pack`](examples/reference-pack) 是一份可直接 `octant-lint --strict` 校验的示例内容包（先锋 / 星术士 / 游侠各 E/Q 技能 + 1 个 `timeline` 演出演示技能 `astral/resonance`（含 tick 0/50 音效提示）、5 条配方、3 条动画时间线、粒子预设与占位资源包资产），可作为自建职业、技能与配方的起点；它是示例与集成夹具，不是正式内容基线。

## 常用命令

所有 `/octant` 子命令继承 `octant.admin` 权限（默认仅 OP 与控制台可用）。

| 命令 | 说明 |
| --- | --- |
| `/octant status` | 查看版本、版本线、服务端/Java/compat、模块数与能力位 |
| `/octant doctor` | 执行 9 项健康检查并给出 `verdict=PASS\|WARN\|FAIL` 与修复建议 |
| `/octant modules` | 列出模块及其生命周期状态 |
| `/octant dump` | 生成脱敏诊断包到 `plugins/Octant/dumps/`，保留最近 10 份 |
| `/octant flush` | 同步刷新 data 写队列与 tx journal 队列 |
| `/octant preflight` | 只读持久化预检：数据目录可写、磁盘余量、SQLite WAL 残留、最近冷备新鲜度 |
| `/octant reload` | 刷新配置快照；`reload action` / `reload craft` / `reload all` 重载对应内容 |
| `/octant action <list\|stages\|cast\|reload>` | 查看技能与阶段目录、施放技能或重载技能表 |
| `/octant tx status` | 查看事务账本、恢复、票据与幂等指标 |

## 项目结构

```text
Octant/
├── assets/                README 标题横幅与展示资源
├── api-baseline/          公开 API 签名与 JVM 描述符基线（apiCheck 强制比对）
├── octant-api/            公开 API 契约（Java 21，无实现依赖）
├── octant-core/           1.21 线内核（Spigot 基线 + Paper 增强）
├── octant-core-26/        26.x 线内核与加载器
├── octant-lint/           纯 JVM 离线校验与模拟目标工具
├── octant-bench/          纯 JVM 性能基准 harness
├── octant-libs/           离线依赖库打包
├── probe-alpha/           服务端验收探针
├── probe-beta/            下游契约探针
├── persist-probe/         持久化演练开发探针（不进 dist）
├── compat-sample/         安全 Bukkit API 子集双基线编译样例
├── examples/              下游可安装 starter、示例内容包与 lint 正负夹具
├── libs/                  下游 API 三件、内核两件与 SHA256SUMS 的稳定位置
├── dist/                  预构建发布物（正式物进 dist/<版本>，验收探针进 dev/）
├── tools/                 离线门禁、演练脚本、冷备工具与性能基线归档
└── .github/workflows/     CI 与夜间四端冒烟工作流
```

## 质量与持续集成

| 维度 | 当前基线 |
| --- | --- |
| 单元测试 | 40 个测试类 / 634 条用例（JUnit 5，`octant-core` / `octant-lint` / `octant-bench`），0 失败 / 0 跳过 |
| 离线门禁 | 下游 starter、lint、参考内容包、持久化、备份、性能基线与工具自测均有 Python 门禁脚本；`tools/verify-*.py --self-test` 使用独立合成夹具防假绿 |
| 真实服务端 | Paper / Spigot × 1.21.11 / 26.3 四端探针覆盖模块启动、技能、脚本、资源包资产、动画、菜单模型、运维命令、备份/还原与性能长稳 |
| 持久化与备份 | SQLite / MySQL 批量写测试、冷备校验/还原/轮转与隔离 MySQL 演练；单机样本，不构成数据库 SLA |
| 持续集成 | GitHub Actions 执行构建、单测、`apiCheck`（以 `api-baseline/octant-api.txt` 为准，缺失或不一致即失败）、`compatCheck`、下游 starter、离线门禁与夜间四端冒烟；真实服务端/MySQL 演练需本机模板，不在云端 runner 运行 |
| 发布供应链 | Release 资产附 `SHA256SUMS.txt`、CycloneDX 1.5 SBOM（官方 JSON Schema 校验）与 Sigstore 无密钥签名包（`.sigstore.json`，可用 `cosign` 独立验签） |

本地复核构建与常用门禁：

```bash
./gradlew build --console=plain
python tools/verify-downstream-sample.py
python tools/verify-lint.py
python tools/verify-reference-pack.py --self-test
```

## 社区与贡献

- **问题与缺陷**：请使用 [GitHub Issues](https://github.com/Atelier-Official/Octant/issues) 的表单提交，附版本、服务端/Java 版本、`/octant doctor` 输出、复现步骤与脱敏日志。
- **想法与用法交流**：欢迎到 [Atelier-Official Discussions](https://github.com/orgs/Atelier-Official/discussions) 的 Q&A、Ideas、Show and tell 分区。
- **贡献代码或文档**：请先阅读 [贡献指南](https://github.com/Atelier-Official/.github/blob/main/CONTRIBUTING.md) 与 [工坊公约](https://github.com/Atelier-Official/.github/blob/main/CODE_OF_CONDUCT.md)；较大的改动建议先开 Issue/Discussion 对齐方向。
- **安全漏洞**：请**不要**公开提交 Issue，使用仓库 `Security` → `Report a vulnerability` 私密报告，详见 [安全策略](https://github.com/Atelier-Official/.github/blob/main/SECURITY.md)。
- **支持范围与 EOL**：支持矩阵、社区支持方式与版本维护政策见 [组织 SUPPORT](https://github.com/Atelier-Official/.github/blob/main/SUPPORT.md) 与发布说明；本开源项目按社区尽力而为提供支持，不附带商业 SLA。

## 许可与第三方组件

- Octant 项目代码与文档以 **[MIT License](LICENSE)** 发布，Copyright © 2026 Atelier-Official。
- 随发布物分发的第三方组件见 [`NOTICE`](NOTICE)：SQLite JDBC（Apache-2.0）、SnakeYAML（Apache-2.0，内嵌于 `octant-lint` / `octant-bench` fat jar）、MySQL Connector/J（GPLv2 with Universal FOSS Exception，作为独立第三方库随 `Octant-<版本>-libs.zip` 附带，可自备兼容 JDBC 驱动或改用 SQLite）。
- 第三方组件许可证全文以组件随附文本为准；本仓库不构成法律意见。`Atelier-Official` 名称、徽记与品牌视觉不随代码许可授予商标权。

---

<p align="center">
  <sub>⚔ 把重复的轮子磨成可靠的轴承，让上层玩法专注于「好玩」本身。—— Atelier-Official · 异世界工坊</sub>
</p>
