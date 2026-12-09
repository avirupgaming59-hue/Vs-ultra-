package com.vsultra.app.core.agent

import com.vsultra.app.core.runtime.RuntimeManager
import com.vsultra.app.core.storage.InternalStorageManager
import com.vsultra.app.domain.BuildDoctorReport
import com.vsultra.app.domain.EnvironmentScope
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

/**
 * Gradle & Android SDK Doctor (`AndroidBuildDoctor`).
 * Performs pre-flight JDK/SDK/wrapper/AGP-matrix/ARM64-aapt2 inspection,
 * queries live documentation via AgentBrowserSubsystem when mismatches arise,
 * applies safe non-destructive fixes, and verifies builds via `./gradlew`.
 */
class AndroidBuildDoctor(
    private val storage: InternalStorageManager,
    private val runtime: RuntimeManager,
    private val browserSubsystem: AgentBrowserSubsystem,
) {
    private val _latestReport = MutableStateFlow<BuildDoctorReport?>(null)
    val latestReport: StateFlow<BuildDoctorReport?> = _latestReport.asStateFlow()

    suspend fun inspectEnvironment(
        scope: EnvironmentScope,
        workspaceSlugOrProjectId: String,
    ): BuildDoctorReport = withContext(Dispatchers.IO) {
        val dir = storage.baseDirFor(scope, workspaceSlugOrProjectId)
        val issues = mutableListOf<String>()

        val javaHome = System.getenv("JAVA_HOME").orEmpty().ifBlank { System.getProperty("java.home").orEmpty() }
        val javaVerProp = System.getProperty("java.version").orEmpty()
        val jdkMajor = parseJdkMajor(javaVerProp)
        val jdkInfo = "JDK $javaVerProp (major=$jdkMajor, home=${javaHome.ifBlank { "unknown" }})"

        val sdkRoot = listOfNotNull(
            System.getenv("ANDROID_SDK_ROOT")?.takeIf { it.isNotBlank() },
            System.getenv("ANDROID_HOME")?.takeIf { it.isNotBlank() },
            "/data/data/com.termux/files/home/android-sdk".takeIf { File(it).exists() },
        ).firstOrNull().orEmpty()

        val cmdlineToolsPath = if (sdkRoot.isNotBlank()) {
            listOf(
                File(sdkRoot, "cmdline-tools/latest/bin/sdkmanager"),
                File(sdkRoot, "cmdline-tools/bin/sdkmanager"),
                File(sdkRoot, "tools/bin/sdkmanager"),
            ).firstOrNull { it.exists() }?.absolutePath.orEmpty()
        } else ""

        val wrapperFile = File(dir, "gradle/wrapper/gradle-wrapper.properties")
        val wrapperText = if (wrapperFile.exists()) wrapperFile.readText() else ""
        val gradleVer = Regex("""gradle-(\d+\.\d+(?:\.\d+)?)-(?:bin|all)\.zip""")
            .find(wrapperText)?.groupValues?.getOrNull(1).orEmpty()

        val libsToml = File(dir, "gradle/libs.versions.toml")
        val rootGradle = File(dir, "build.gradle.kts")
        val appGradle = File(dir, "app/build.gradle.kts")
        val combinedGradleText = buildString {
            if (libsToml.exists()) appendLine(libsToml.readText())
            if (rootGradle.exists()) appendLine(rootGradle.readText())
            if (appGradle.exists()) appendLine(appGradle.readText())
        }
        val agpVer = extractAgpVersion(combinedGradleText)
        val kotlinVer = extractKotlinVersion(combinedGradleText)

        val arch = System.getProperty("os.arch").orEmpty().ifBlank { android.os.Build.SUPPORTED_ABIS.firstOrNull().orEmpty() }
        val isArm64 = arch.contains("aarch64", ignoreCase = true) || arch.contains("arm64", ignoreCase = true)
        val arm64Aapt2 = findExecutableArm64Aapt2(sdkRoot)
        val gradlePropsFile = File(dir, "gradle.properties")
        val gradlePropsText = if (gradlePropsFile.exists()) gradlePropsFile.readText() else ""

        val arm64Status = when {
            !isArm64 -> "x86_64 host ($arch); Maven aapt2 supported natively"
            arm64Aapt2 != null && gradlePropsText.contains("android.aapt2FromMavenOverride") ->
                "ARM64 host: aapt2FromMavenOverride configured ($arm64Aapt2)"
            arm64Aapt2 != null ->
                "ARM64 host: local ARM64 aapt2 found at $arm64Aapt2 (override not set yet)"
            else ->
                "ARM64 host ($arch): local ARM64 aapt2 not found on disk"
        }

        if (jdkMajor in 1..16) {
            issues += "JDK major $jdkMajor detected; modern AGP 8+/9+ requires JDK 17 or 21."
        }
        if (wrapperFile.exists() && gradleVer.isBlank()) {
            issues += "Malformed gradle-wrapper.properties (missing valid distributionUrl gradle-X.Y-bin.zip)."
        }
        if (agpVer.isNotBlank() && gradleVer.isNotBlank()) {
            val minGradle = minimumGradleForAgp(agpVer)
            if (minGradle != null && compareSemver(gradleVer, minGradle) < 0) {
                issues += "AGP $agpVer requires Gradle >= $minGradle, but wrapper uses $gradleVer."
            }
        }
        if (isArm64 && arm64Aapt2 != null && !gradlePropsText.contains("android.aapt2FromMavenOverride")) {
            issues += "ARM64 host missing android.aapt2FromMavenOverride=$arm64Aapt2 in gradle.properties."
        }
        if (wrapperFile.exists() && sdkRoot.isBlank()) {
            issues += "ANDROID_SDK_ROOT / ANDROID_HOME is unset on host environment."
        } else if (sdkRoot.isNotBlank() && !File(sdkRoot, "licenses").exists()) {
            issues += "Android SDK licenses directory missing under $sdkRoot/licenses."
        }

        val licensesStatus = when {
            sdkRoot.isBlank() -> "No SDK root configured"
            File(sdkRoot, "licenses/android-sdk-license").exists() -> "Accepted ($sdkRoot/licenses)"
            else -> "Pending acceptance"
        }

        val report = BuildDoctorReport(
            jdkInfo = jdkInfo,
            androidSdkRoot = sdkRoot.ifBlank { "(unset)" },
            cmdlineToolsPath = cmdlineToolsPath.ifBlank { "(not found)" },
            gradleWrapperVersion = gradleVer.ifBlank { "(missing)" },
            agpVersion = agpVer.ifBlank { "(not detected)" },
            kotlinVersion = kotlinVer.ifBlank { "(not detected)" },
            cpuArch = arch,
            arm64Aapt2Status = arm64Status,
            sdkLicensesStatus = licensesStatus,
            issues = issues,
            ready = issues.isEmpty(),
        )
        _latestReport.value = report
        report
    }

    suspend fun diagnoseWithLiveLookup(
        scope: EnvironmentScope,
        workspaceSlugOrProjectId: String,
        errorLog: String = "",
    ): Pair<BuildDoctorReport, String> {
        val base = inspectEnvironment(scope, workspaceSlugOrProjectId)
        val lookupNotes = StringBuilder()
        if (base.issues.isNotEmpty() || errorLog.isNotBlank()) {
            val query = when {
                errorLog.contains("aapt2", ignoreCase = true) -> "android gradle plugin aapt2FromMavenOverride arm64"
                base.agpVersion.isNotBlank() -> "Android Gradle plugin ${base.agpVersion} minimum required Gradle version"
                else -> "Android Gradle plugin Gradle JDK compatibility matrix developer.android.com"
            }
            val searchHits = browserSubsystem.webSearch(query, preferredDomain = "developer.android.com", maxResults = 3)
            searchHits.onSuccess { hits ->
                if (hits.isNotEmpty()) {
                    lookupNotes.appendLine("Live Docs Compatibility References:")
                    hits.forEach { h ->
                        lookupNotes.appendLine("- ${h.title} (${h.url}): ${h.snippet}")
                    }
                    val firstDoc = browserSubsystem.fetchDocs(hits.first().url).getOrNull()
                    if (!firstDoc.isNullOrBlank()) {
                        lookupNotes.appendLine("Extracted Snippet: ${firstDoc.take(600)}")
                    }
                }
            }.onFailure {
                lookupNotes.appendLine("Offline matrix fallback used (${it.message}).")
            }
        }
        return base to lookupNotes.toString().trim()
    }

    suspend fun applySafeFixesAndVerify(
        scope: EnvironmentScope,
        workspaceSlugOrProjectId: String,
        runGradleVerify: Boolean = true,
    ): BuildDoctorReport = withContext(Dispatchers.IO) {
        val dir = storage.baseDirFor(scope, workspaceSlugOrProjectId)
        val pre = inspectEnvironment(scope, workspaceSlugOrProjectId)
        val fixes = mutableListOf<String>()

        // 1. Safe Gradle Wrapper upgrade if AGP requires newer Gradle
        val wrapperFile = File(dir, "gradle/wrapper/gradle-wrapper.properties")
        if (wrapperFile.exists()) {
            val raw = wrapperFile.readText()
            val targetMin = minimumGradleForAgp(pre.agpVersion) ?: "8.11.1"
            val currentVer = pre.gradleWrapperVersion
            val needsUpgrade = currentVer.isBlank() || compareSemver(currentVer, targetMin) < 0
            if (needsUpgrade) {
                val upgradedUrl = "https\\://services.gradle.org/distributions/gradle-$targetMin-bin.zip"
                val updated = if (raw.contains("distributionUrl=")) {
                    raw.replace(Regex("""distributionUrl=.*"""), "distributionUrl=$upgradedUrl")
                } else {
                    "$raw\ndistributionUrl=$upgradedUrl\n"
                }
                wrapperFile.writeText(updated)
                fixes += "Updated gradle-wrapper.properties distributionUrl to Gradle $targetMin for AGP ${pre.agpVersion.ifBlank { "8.x" }} compatibility."
            }
        }

        // 2. Safe ARM64 aapt2FromMavenOverride ONLY if genuine executable binary exists on disk
        val sdkRoot = pre.androidSdkRoot.takeIf { it != "(unset)" }.orEmpty()
        val arm64Aapt2 = findExecutableArm64Aapt2(sdkRoot)
        val gradlePropsFile = File(dir, "gradle.properties")
        if (arm64Aapt2 != null && (pre.cpuArch.contains("aarch64", true) || pre.cpuArch.contains("arm64", true))) {
            val curProps = if (gradlePropsFile.exists()) gradlePropsFile.readText() else ""
            if (!curProps.contains("android.aapt2FromMavenOverride")) {
                val line = "android.aapt2FromMavenOverride=$arm64Aapt2"
                gradlePropsFile.writeText(curProps.trimEnd() + "\n$line\n")
                fixes += "Configured $line in gradle.properties."
            }
        }

        // 3. Ensure safe org.gradle.jvmargs if gradle.properties lacks memory cap
        if (gradlePropsFile.exists()) {
            val curProps = gradlePropsFile.readText()
            if (!curProps.contains("org.gradle.jvmargs")) {
                gradlePropsFile.writeText(curProps.trimEnd() + "\norg.gradle.jvmargs=-Xmx2048m -Dfile.encoding=UTF-8\n")
                fixes += "Added bounded org.gradle.jvmargs=-Xmx2048m to gradle.properties."
            }
        }

        // 4. Verify build if gradlew exists and requested
        var verifyOut = ""
        val gradlewFile = File(dir, "gradlew")
        var buildReady = pre.issues.isEmpty() || fixes.isNotEmpty()
        if (runGradleVerify && gradlewFile.exists()) {
            if (!gradlewFile.canExecute()) runCatching { gradlewFile.setExecutable(true, false) }
            val execRes = runtime.executeCommand("./gradlew assembleDebug --stacktrace", scope, workspaceSlugOrProjectId)
            verifyOut = "exit=${execRes.exitCode}\n${execRes.stdout.takeLast(800)}\n${execRes.stderr.takeLast(600)}".trim()
            buildReady = execRes.exitCode == 0
        } else if (!gradlewFile.exists()) {
            verifyOut = "No gradlew script inside workspace directory (${dir.absolutePath}); static pre-flight fixes applied."
        }

        val post = inspectEnvironment(scope, workspaceSlugOrProjectId).copy(
            autoFixesApplied = fixes,
            verificationOutput = verifyOut,
            ready = buildReady && (!gradlewFile.exists() || verifyOut.startsWith("exit=0")),
        )
        _latestReport.value = post
        post
    }

    private fun findExecutableArm64Aapt2(sdkRoot: String): String? {
        val candidates = buildList {
            add(File("/data/data/com.termux/files/usr/bin/aapt2"))
            if (sdkRoot.isNotBlank()) {
                val btDir = File(sdkRoot, "build-tools")
                btDir.listFiles()?.sortedByDescending { it.name }?.forEach { ver ->
                    add(File(ver, "aapt2"))
                }
            }
        }
        return candidates.firstOrNull { it.exists() && it.isFile && it.canExecute() }?.absolutePath
    }

    internal fun minimumGradleForAgp(agpVersion: String): String? {
        val parts = agpVersion.trim().split('.')
        val major = parts.getOrNull(0)?.toIntOrNull() ?: return null
        val minor = parts.getOrNull(1)?.toIntOrNull() ?: 0
        return when {
            major >= 9 -> "9.0.0"
            major == 8 && minor >= 11 -> "8.13"
            major == 8 && minor >= 9 -> "8.11.1"
            major == 8 && minor >= 7 -> "8.9"
            major == 8 && minor >= 5 -> "8.7"
            major == 8 -> "8.4"
            major == 7 -> "7.5"
            else -> null
        }
    }

    internal fun compareSemver(a: String, b: String): Int {
        val pa = a.split('.').map { it.toIntOrNull() ?: 0 }
        val pb = b.split('.').map { it.toIntOrNull() ?: 0 }
        val maxLen = maxOf(pa.size, pb.size)
        for (i in 0 until maxLen) {
            val va = pa.getOrElse(i) { 0 }
            val vb = pb.getOrElse(i) { 0 }
            if (va != vb) return va.compareTo(vb)
        }
        return 0
    }

    private fun parseJdkMajor(version: String): Int {
        val parts = version.trim().split('.', '_', '-')
        val first = parts.firstOrNull()?.toIntOrNull() ?: return 0
        return if (first == 1) parts.getOrNull(1)?.toIntOrNull() ?: 8 else first
    }

    private fun extractAgpVersion(text: String): String =
        Regex("""agp\s*=\s*"(\d+\.\d+\.\d+[^"]*)"""").find(text)?.groupValues?.getOrNull(1)
            ?: Regex("""com\.android\.(?:application|library).*?version\s+"(\d+\.\d+\.\d+[^"]*)"""").find(text)?.groupValues?.getOrNull(1)
            ?: ""

    private fun extractKotlinVersion(text: String): String =
        Regex("""kotlin\s*=\s*"(\d+\.\d+\.\d+[^"]*)"""").find(text)?.groupValues?.getOrNull(1)
            ?: Regex("""org\.jetbrains\.kotlin\.android.*?version\s+"(\d+\.\d+\.\d+[^"]*)"""").find(text)?.groupValues?.getOrNull(1)
            ?: ""
}
