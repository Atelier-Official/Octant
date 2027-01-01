/*
 * Octant 多模块工程入口。
 *
 * 仓库策略：
 * - 插件仓库与依赖仓库都集中在 settings 中声明，子模块不允许各自加仓库，
 *   避免构建脚本里出现来源不一致的 paper-api。
 * - PaperMC 仓库只用于 paper-api；其他依赖走 Maven Central。
 * - 1.3.0 起 paper-api / spigot-api 全部写时间戳构建坐标（如 1.21.11-R0.1-20261212.192922-92）：
 *   Gradle 会把这类“唯一快照版本”映射到仓库的 -SNAPSHOT 目录按时间戳文件名下载，不随上游新构建漂移；
 *   校验和固化在 gradle/verification-metadata.xml（见 docs/09 §2.3）。
 *
 * 模块划分：
 * - octant-api       下游可见的稳定契约，Java 21，不依赖 Paper 实现；
 * - octant-core      1.21 线内核构件；
 * - octant-core-26   26.x 线内核构件，复用 core 的 common 源集；
 * - probe-alpha/beta P0 类共享验证插件，不是正式交付物。
 * - octant-lint      纯 JVM 离线校验（lint）与模拟目标（simulate）工具，不进入服务端内核。
 * - octant-bench     纯 JVM 性能基准 harness（无外部基准框架，nanoTime 预热+多轮采样）。
 * - compat-sample    安全 Bukkit API 子集的双基线编译样例，不是插件。
 */
pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
    }
}

dependencyResolutionManagement {
    // 禁止子模块私自声明仓库，保证依赖来源可审计。
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        mavenCentral()
        maven {
            name = "papermc"
            url = uri("https://repo.papermc.io/repository/maven-public/")
        }
        maven {
            name = "spigot"
            url = uri("https://hub.spigotmc.org/nexus/content/repositories/snapshots/")
        }
    }
}

rootProject.name = "Octant"

include(
    "octant-api",
    "octant-core",
    "octant-core-26",
    "octant-libs",
    "octant-lint",
    "octant-bench",
    "probe-alpha",
    "probe-beta",
    "persist-probe",
    "compat-sample"
)
