package com.vsultra.app.core.knowledge

import com.vsultra.app.core.github.GitHubService
import com.vsultra.app.core.runtime.CommandSafetyValidator
import com.vsultra.app.domain.SeedRepoEntry
import java.net.URI
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject

data class CrawledRepoBundle(
    val entry: SeedRepoEntry,
    val notModified304: Boolean = false,
    val stars: Int = 0,
    val defaultBranch: String = "main",
    val description: String = "",
    val topics: List<String> = emptyList(),
    val newEtag: String = "",
    val fetchedDocs: Map<String, String> = emptyMap(), // path -> markdown/manifest text
    val discoveredSkillDocs: Map<String, String> = emptyMap(), // skillPath -> raw SKILL.md
    val linkedUpstreamRepos: List<String> = emptyList(),
)

/**
 * Crawls GitHub repositories via REST API + raw.githubusercontent.com with:
 * - ETag conditional requests (`If-None-Match`)
 * - Optional encrypted GitHub token from `GitHubService`
 * - Rate-limit protection (`X-RateLimit-Remaining`)
 * - Discovery of `README.md`, `SKILL.md`, `AGENTS.md`, `CLAUDE.md`, `skills/`, `rules/`, `docs/`, manifests
 */
class GitHubRepoCrawler(
    private val gitHubService: GitHubService? = null,
    private val apiBaseUrl: String = "https://api.github.com",
    private val rawBaseUrl: String = "https://raw.githubusercontent.com",
    httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build(),
) {
    private val httpClient: OkHttpClient = httpClient.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    private val apiHost: String by lazy {
        runCatching { URI(apiBaseUrl).host?.lowercase().orEmpty() }.getOrDefault("api.github.com")
    }

    private fun executeWithSafeRedirects(
        initialUrl: String,
        token: String,
        allowAuth: Boolean,
        acceptHeader: String? = null,
        ifNoneMatch: String = "",
        maxRedirects: Int = 5,
    ): Response {
        var currentUri = URI(initialUrl)
        repeat(maxRedirects + 1) { hop ->
            val currentHost = currentUri.host?.lowercase().orEmpty()
            val sendAuth = allowAuth && token.isNotBlank() && currentHost == apiHost
            val req = Request.Builder()
                .url(currentUri.toString())
                .header("User-Agent", "VS-Shell-Android/1.0")
                .apply {
                    if (!acceptHeader.isNullOrBlank()) header("Accept", acceptHeader)
                    if (sendAuth) header("Authorization", "Bearer $token")
                    if (ifNoneMatch.isNotBlank() && hop == 0) header("If-None-Match", ifNoneMatch)
                }
                .get()
                .build()
            val resp = httpClient.newCall(req).execute()
            if (resp.code in setOf(301, 302, 303, 307, 308)) {
                val loc = resp.header("Location")?.trim().orEmpty()
                resp.close()
                if (loc.isBlank() || hop >= maxRedirects) {
                    throw IllegalStateException("Redirect failed or exceeded max hops ($maxRedirects)")
                }
                currentUri = currentUri.resolve(loc)
            } else {
                return resp
            }
        }
        throw IllegalStateException("Too many redirects")
    }
    fun parseGitHubOwnerAndRepo(urlOrSlug: String): Pair<String, String>? {
        val clean = urlOrSlug.trim().removeSuffix(".git").trimEnd('/')
        if (clean.startsWith("http://") || clean.startsWith("https://")) {
            val uri = runCatching { URI(clean) }.getOrNull() ?: return null
            val segments = uri.path.orEmpty().trim('/').split('/').filter { it.isNotBlank() }
            if (segments.size < 2) return null
            return segments[0] to segments[1]
        }
        val parts = clean.split('/').filter { it.isNotBlank() }
        if (parts.size == 2) return parts[0] to parts[1]
        return null
    }

    suspend fun crawlRepository(
        entry: SeedRepoEntry,
        cachedEtag: String = entry.etag,
        maxSkillFilesPerRepo: Int = 6,
    ): Result<CrawledRepoBundle> = withContext(Dispatchers.IO) {
        val rawResult = runCatching {
            val owner = entry.owner.trim()
            val repo = entry.repo.trim()
            val token = gitHubService?.getStoredToken()?.trim().orEmpty()

            val metaUrl = "${apiBaseUrl.trimEnd('/')}/repos/$owner/$repo"


            var stars = entry.stars
            var defaultBranch = entry.defaultBranch.ifBlank { "main" }
            var description = entry.summary
            var newEtag = cachedEtag
            val topics = mutableListOf<String>()

            executeWithSafeRedirects(
                initialUrl = metaUrl,
                token = token,
                allowAuth = true,
                acceptHeader = "application/vnd.github+json",
                ifNoneMatch = cachedEtag,
            ).use { resp ->
                val remaining = resp.header("X-RateLimit-Remaining")?.toIntOrNull()
                if (resp.code == 304) {
                    return@runCatching CrawledRepoBundle(
                        entry = entry,
                        notModified304 = true,
                        stars = stars,
                        defaultBranch = defaultBranch,
                        description = description,
                        newEtag = cachedEtag,
                    )
                }
                if (resp.code == 403 || resp.code == 429) {
                    val resetInfo = if (remaining == 0) "GitHub API rate limit exhausted (keeping pre-distilled cache)." else "HTTP ${resp.code}"
                    error(resetInfo)
                }
                if (resp.isSuccessful) {
                    newEtag = resp.header("ETag").orEmpty().ifBlank { cachedEtag }
                    val metaJson = JSONObject(resp.body?.string().orEmpty())
                    stars = metaJson.optInt("stargazers_count", stars)
                    defaultBranch = metaJson.optString("default_branch", defaultBranch).ifBlank { "main" }
                    metaJson.optString("description", "").takeIf { it.isNotBlank() }?.let { description = it }
                    val tArr = metaJson.optJSONArray("topics") ?: JSONArray()
                    for (i in 0 until tArr.length()) {
                        tArr.optString(i).takeIf { it.isNotBlank() }?.let { topics += it }
                    }
                } else if (resp.code == 404) {
                    error("Repository $owner/$repo not found (404)")
                }
            }

            // Probe canonical files across root + subdirectories
            val fetchedDocs = linkedMapOf<String, String>()
            val candidateDocPaths = listOf(
                "README.md",
                "SKILL.md",
                "AGENTS.md",
                "CLAUDE.md",
                "MASTER.md",
                "package.json",
                "pyproject.toml",
                "Cargo.toml",
            )
            for (relPath in candidateDocPaths) {
                fetchRawFile(owner, repo, defaultBranch, relPath, token)?.let { text ->
                    fetchedDocs[relPath] = text.take(12_000)
                }
            }

            // Inspect repository contents/tree to locate SKILL.md, rules/, commands/, plugins/, docs/, data/
            val discoveredSkillDocs = linkedMapOf<String, String>()
            fetchedDocs["SKILL.md"]?.let { discoveredSkillDocs["SKILL.md"] = it }

            val treePaths = fetchRepoTreePaths(owner, repo, defaultBranch, token)
            val interestingSkillPaths = treePaths
                .filter { p -> p.endsWith("SKILL.md", ignoreCase = true) && p != "SKILL.md" }
                .take(maxSkillFilesPerRepo)
            for (sp in interestingSkillPaths) {
                fetchRawFile(owner, repo, defaultBranch, sp, token)?.let { md ->
                    discoveredSkillDocs[sp] = md.take(10_000)
                }
            }

            val secondaryRulePaths = treePaths
                .filter { p ->
                    (p.startsWith("rules/") || p.startsWith("commands/") || p.startsWith("plugins/") || p.startsWith("docs/") || p.startsWith("data/")) &&
                        (p.endsWith(".md", ignoreCase = true) || p.endsWith(".json", ignoreCase = true) || p.endsWith(".yaml", ignoreCase = true))
                }
                .take(4)
            for (rp in secondaryRulePaths) {
                if (!fetchedDocs.containsKey(rp)) {
                    fetchRawFile(owner, repo, defaultBranch, rp, token)?.let { txt ->
                        fetchedDocs[rp] = txt.take(6_000)
                    }
                }
            }

            val linkedRepos = extractLinkedGitHubRepos(fetchedDocs["README.md"].orEmpty(), owner, repo)

            CrawledRepoBundle(
                entry = entry,
                notModified304 = false,
                stars = stars,
                defaultBranch = defaultBranch,
                description = description,
                topics = topics,
                newEtag = newEtag,
                fetchedDocs = fetchedDocs,
                discoveredSkillDocs = discoveredSkillDocs,
                linkedUpstreamRepos = linkedRepos,
            )
        }
        rawResult.recoverCatching { err ->
            if (err is kotlinx.coroutines.CancellationException) throw err
            val safeMsg = CommandSafetyValidator.redactSecrets(err.message ?: "Crawl failed")
            throw IllegalStateException(safeMsg)
        }
    }

    private fun fetchRepoTreePaths(
        owner: String,
        repo: String,
        branch: String,
        token: String,
    ): List<String> {
        val treeUrl = "${apiBaseUrl.trimEnd('/')}/repos/$owner/$repo/git/trees/$branch?recursive=1"
        return runCatching {
            executeWithSafeRedirects(
                initialUrl = treeUrl,
                token = token,
                allowAuth = true,
                acceptHeader = "application/vnd.github+json",
            ).use { resp ->
                if (!resp.isSuccessful) return emptyList()
                val arr = JSONObject(resp.body?.string().orEmpty()).optJSONArray("tree") ?: return emptyList()
                buildList {
                    for (i in 0 until minOf(arr.length(), 400)) {
                        val obj = arr.optJSONObject(i) ?: continue
                        if (obj.optString("type") == "blob") {
                            obj.optString("path").takeIf { it.isNotBlank() }?.let { add(it) }
                        }
                    }
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun fetchRawFile(
        owner: String,
        repo: String,
        branch: String,
        relativePath: String,
    ): String? {
        val url = "${rawBaseUrl.trimEnd('/')}/$owner/$repo/$branch/$relativePath"
        return runCatching {
            // Never attach GitHub Authorization headers to public raw.githubusercontent.com requests
            executeWithSafeRedirects(
                initialUrl = url,
                token = "",
                allowAuth = false,
            ).use { resp ->
                if (resp.isSuccessful) resp.body?.string()?.takeIf { it.isNotBlank() } else null
            }
        }.getOrNull()
    }

    private fun extractLinkedGitHubRepos(readme: String, currentOwner: String, currentRepo: String): List<String> {
        if (readme.isBlank()) return emptyList()
        val regex = Regex("""https://github\.com/([A-Za-z0-9_.-]+)/([A-Za-z0-9_.-]+)""")
        return regex.findAll(readme)
            .map { "https://github.com/${it.groupValues[1]}/${it.groupValues[2]}" }
            .filterNot { it.equals("https://github.com/$currentOwner/$currentRepo", ignoreCase = true) }
            .distinct()
            .take(15)
            .toList()
    }
}
