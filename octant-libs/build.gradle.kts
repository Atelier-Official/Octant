/*
 * octant-libs：离线库包。
 *
 * 这个模块不产出 Java 代码，只负责把固定坐标、固定版本的库收集成
 * Octant-<ver>-libs.zip，并生成 manifest.yml 与 .sha256 边车。
 * 核心 jar 不 shade 任何 JDBC 驱动；断网服只需把 zip 放到
 * plugins/Octant/offline-libs.zip，loader 会自动解压并校验。
 */
plugins {
    base
}

val sqliteVersion = "3.46.1.0"
val sqliteCoordinate = "org.xerial:sqlite-jdbc:$sqliteVersion"
val mysqlVersion = "9.1.0"
val mysqlCoordinate = "com.mysql:mysql-connector-j:$mysqlVersion"

// 只解析直接依赖，避免 JDBC 驱动的传递依赖被误打进离线包。
val offlineLibs: Configuration by configurations.creating {
    isTransitive = false
}

dependencies {
    add(offlineLibs.name, sqliteCoordinate)
    add(offlineLibs.name, mysqlCoordinate)
}

val generatedManifest = layout.buildDirectory.file("generated/libs/manifest.yml")

tasks.register("generateLibsManifest") {
    inputs.files(offlineLibs)
    outputs.file(generatedManifest)

    doLast {
        val files = offlineLibs.files
        check(files.size == 2) {
            "离线库包应包含 sqlite 与 mysql 两个驱动，实际为 ${files.size} 个: $files"
        }
        val jars = files.associateBy { it.name }
        val sqliteJar = jars["sqlite-jdbc-$sqliteVersion.jar"]
            ?: error("离线库包缺少 sqlite-jdbc-$sqliteVersion.jar: $files")
        val mysqlJar = jars["mysql-connector-j-$mysqlVersion.jar"]
            ?: error("离线库包缺少 mysql-connector-j-$mysqlVersion.jar: $files")
        val output = generatedManifest.get().asFile
        output.parentFile.mkdirs()
        output.writeText("""
            schema-version: 1
            bundle: Octant-${project.version}-libs.zip
            libraries:
              - id: sqlite-driver
                coordinate: $sqliteCoordinate
                path: libs/org/xerial/sqlite-jdbc/$sqliteVersion/sqlite-jdbc-$sqliteVersion.jar
                sha256: ${sha256(sqliteJar)}
                bytes: ${sqliteJar.length()}
                class-major: ${classMajor(sqliteJar)}
                module: data
                required: false
              - id: mysql-driver
                coordinate: $mysqlCoordinate
                path: libs/com/mysql/mysql-connector-j/$mysqlVersion/mysql-connector-j-$mysqlVersion.jar
                sha256: ${sha256(mysqlJar)}
                bytes: ${mysqlJar.length()}
                class-major: ${classMajor(mysqlJar)}
                module: data
                required: false
        """.trimIndent() + "\n")
        println("Octant libs manifest: $sqliteCoordinate sha256=${sha256(sqliteJar)}")
        println("Octant libs manifest: $mysqlCoordinate sha256=${sha256(mysqlJar)}")
    }
}

tasks.register<Zip>("octantLibsZip") {
    dependsOn("generateLibsManifest")
    archiveBaseName.set("Octant")
    archiveClassifier.set("libs")
    destinationDirectory.set(layout.buildDirectory.dir("libs"))
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true

    from(offlineLibs) {
        into("libs/org/xerial/sqlite-jdbc/$sqliteVersion")
        rename { "sqlite-jdbc-$sqliteVersion.jar" }
        include { it.name == "sqlite-jdbc-$sqliteVersion.jar" }
    }
    from(offlineLibs) {
        into("libs/com/mysql/mysql-connector-j/$mysqlVersion")
        rename { "mysql-connector-j-$mysqlVersion.jar" }
        include { it.name == "mysql-connector-j-$mysqlVersion.jar" }
    }
    from(generatedManifest)

    doLast {
        val archive = archiveFile.get().asFile
        val sidecar = archive.parentFile.resolve(archive.name + ".sha256")
        sidecar.writeText(sha256(archive) + "\n")
        println("Octant offline libs: ${archive.absolutePath}")
        println("Octant offline libs sha256: ${sha256(archive)}")
    }
}

tasks.named("assemble") {
    dependsOn("octantLibsZip")
}

fun sha256(file: File): String {
    val digest = java.security.MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
        val buffer = ByteArray(8192)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) {
                break
            }
            digest.update(buffer, 0, read)
        }
    }
    return java.util.HexFormat.of().formatHex(digest.digest())
}

fun classMajor(file: File): Int {
    var max = 0
    java.util.zip.ZipFile(file).use { zip ->
        val entries = zip.entries()
        while (entries.hasMoreElements()) {
            val entry = entries.nextElement()
            if (entry.isDirectory || !entry.name.endsWith(".class")) {
                continue
            }
            zip.getInputStream(entry).use { input ->
                val header = input.readNBytes(8)
                if (header.size < 8) {
                    return@use
                }
                val buffer = java.nio.ByteBuffer.wrap(header)
                if (buffer.getInt(0) != 0xCAFEBABE.toInt()) {
                    return@use
                }
                val major = buffer.getShort(6).toInt() and 0xFFFF
                if (major > max) {
                    max = major
                }
            }
        }
    }
    return max
}
