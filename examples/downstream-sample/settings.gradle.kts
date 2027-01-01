/*
 * 下游接入样例（独立构建，不属于根工程）：
 * 验证“只用仓库坐标就能编译一个依赖 Octant 的下游插件”。
 *
 * 使用步骤（在仓库根目录执行）：
 *   1) gradlew :octant-api:publishAllPublicationsToProjectRepoRepository   // 发布到 ./repo
 *      （或 gradlew :octant-api:publishToMavenLocal 发布到 ~/.m2）
 *   2) gradlew -p examples/downstream-sample compileJava
 *
 * 仓库顺序：先看根仓库旁的 ./repo，再看 mavenLocal()。
 */
pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        maven {
            name = "octantRepo"
            url = uri(file("../../repo"))
        }
        mavenLocal()
        mavenCentral()
        maven { url = uri("https://repo.papermc.io/repository/maven-public/") }
        maven { url = uri("https://hub.spigotmc.org/nexus/content/repositories/snapshots/") }
    }
}

rootProject.name = "octant-downstream-sample"
