# 从腾讯云镜像预热 Gradle 9.5.0 all 包到 Wrapper 缓存。
#
# 背景：腾讯镜像对普通 Java 下载会返回 989 字节的反爬脚本，Gradle Wrapper
# 直接下载会报 "zip END header not found"。本脚本用浏览器 User-Agent 与
# Referer 取到真实 zip，校验官方 SHA-256 后放进 Wrapper 缓存目录；之后
# IDEA / gradlew 会直接解压本地包，不再访问 services.gradle.org。
#
# 用法（在项目根目录）：
#   pwsh -File .\tools\install-gradle-tencent.ps1
#
# 若脚本执行策略拦截，可临时：
#   pwsh -ExecutionPolicy Bypass -File .\tools\install-gradle-tencent.ps1

$ErrorActionPreference = 'Stop'

$Version = '9.5.0'
$Url = "https://mirrors.cloud.tencent.com/gradle/gradle-$Version-all.zip"
$ExpectedSha256 = 'a3c4ba4aca8f0075688b9c5b18939fd28e8cb4357c227da5c1d9f38343791439'

# Gradle Wrapper 对 distributionUrl 做哈希后得到的缓存目录名。
# URL 不变时该目录名稳定；若以后升级版本，需同步更新这里。
$CacheDir = Join-Path $env:USERPROFILE ".gradle\wrapper\dists\gradle-$Version-all\1rsjz3joo2ioxecfvvnmxyd43"
$ZipPath = Join-Path $CacheDir "gradle-$Version-all.zip"
$Installed = Join-Path $CacheDir "gradle-$Version\bin\gradle.bat"

if (Test-Path -LiteralPath $Installed) {
    Write-Output "Gradle $Version all 已解压到 $CacheDir，无需重复下载。"
    exit 0
}

New-Item -ItemType Directory -Force -Path $CacheDir | Out-Null
$TempZip = Join-Path $env:TEMP "gradle-$Version-all.zip"

Write-Output "下载腾讯镜像：$Url"
Invoke-WebRequest `
    -Uri $Url `
    -UserAgent 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Safari/537.36' `
    -Headers @{ 'Referer' = 'https://mirrors.cloud.tencent.com/gradle/' } `
    -OutFile $TempZip `
    -TimeoutSec 600

$ActualSha256 = (Get-FileHash -LiteralPath $TempZip -Algorithm SHA256).Hash.ToLowerInvariant()
if ($ActualSha256 -ne $ExpectedSha256) {
    Remove-Item -LiteralPath $TempZip -Force -ErrorAction SilentlyContinue
    throw "SHA-256 不匹配：期望 $ExpectedSha256，实际 $ActualSha256"
}

Copy-Item -LiteralPath $TempZip -Destination $ZipPath -Force
Remove-Item -LiteralPath "$CacheDir\gradle-$Version-all.zip.sha256.part" -Force -ErrorAction SilentlyContinue
Remove-Item -LiteralPath $TempZip -Force -ErrorAction SilentlyContinue

Write-Output "已写入：$ZipPath"
Write-Output "SHA-256 校验通过。下一次 IDEA Sync 或 gradlew 会解压该包。"
