package com.torch.mcserver

import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * 服务端核心目录：让使用者自己挑「核心 → MC 版本 → 构建」。
 *
 * 两个数据源：
 *  1. FastMirror（优先）——有完整核心列表 / 版本 / 构建，见 https://www.fastmirror.net/
 *  2. BMCLAPI（兜底）——只有原版 server.jar，见 https://bmclapi2.bangbang93.com/
 *
 * 两边接口都不返回图标，图标按名字/分类在本地映射（见 [CoreIcons]）。
 */
open class CoreCatalog(
    private val json: kotlinx.serialization.json.Json = CoreDownloader.DEFAULT_JSON,
) {
    /** 当前实际生效的源（自动探测结果：FastMirror → BMCLAPI → PaperMC）。 */
    var activeSource: Source = Source.FASTMIRROR
        private set

    /** 数据源。 */
    enum class Source(val label: String) {
        FASTMIRROR("FastMirror"),
        BMCLAPI("BMCLAPI"),
        PAPERMC("PaperMC"),
    }

    /** 核心分类。 */
    enum class Category(val id: String, val label: String) {
        VANILLA("vanilla", "原版"),
        PURE("pure", "纯净"),
        MOD("mod", "模组"),
        PROXY("proxy", "代理"),
        BEDROCK("bedrock", "基岩版"),
        UNKNOWN("unknown", "其他"),
        ;

        companion object {
            fun fromId(id: String?): Category =
                entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: UNKNOWN
        }
    }

    /** 一个可选的核心（带图标）。 */
    @Serializable
    data class Core(
        val name: String,
        val category: Category,
        val icon: String,
        val homepage: String? = null,
        val recommended: Boolean = false,
        val source: Source,
        val mcVersions: List<String> = emptyList(),
    )

    /** 一个可选的 MC 版本（带图标）。 */
    @Serializable
    data class Version(
        val core: String,
        val mcVersion: String,
        val icon: String,
        val isRelease: Boolean,
        val source: Source,
    )

    /** 一个可选的具体构建。 */
    @Serializable
    data class Build(
        val core: String,
        val mcVersion: String,
        val build: String,
        val sha1: String?,
        val updateTime: String?,
        val source: Source,
    )

    /** 最终可下载产物。 */
    data class Artifact(
        val url: String,
        val sha1: String?,
        val fileName: String,
        val core: String,
        val mcVersion: String,
        val build: String,
        val source: Source,
    )

    companion object {
        const val FM_API = "https://download.fastmirror.net/api/v3"
        const val FM_DOWNLOAD = "https://download.fastmirror.net/download"
        const val BMCL_HOST = "https://bmclapi2.bangbang93.com"
        const val MOJANG_MANIFEST_FALLBACK = "https://piston-meta.mojang.com/mc/game/version_manifest_v2.json"
        // PaperMC 官方 v3 (Fill) API —— 老 api.papermc.io/v2 已于 2026-07 下线。
        const val PAPERMC_API = "https://fill.papermc.io/v3"
    }

    /**
     * 1) 列核心。自动按 FastMirror → BMCLAPI → PaperMC 优先级探测，
     * 第一个成功的源生效，按该源的数据格式解析。每个核心都带 [Core.source]，
     * activeSource 记录本次实际生效的源。
     */
    suspend fun listCores(): List<Core> {
        val order = listOf(Source.FASTMIRROR, Source.BMCLAPI, Source.PAPERMC)
        for (source in order) {
            val cores = try {
                when (source) {
                    Source.FASTMIRROR -> listFastCores()
                    Source.BMCLAPI -> listBmclCores()
                    Source.PAPERMC -> listPaperCores()
                }
            } catch (t: Throwable) {
                emptyList() // 有意降级：该源不可用，交给下一个
            }
            if (cores.isNotEmpty()) {
                activeSource = source
                return cores
            }
        }
        throw ServerException(ErrorCode.NETWORK_ERROR, "三个数据源都不可用，无法列出核心")
    }

    /** FastMirror 格式：data 是核心数组，tag 分类，mc_versions 版本列表。 */
    private suspend fun listFastCores(): List<Core> {
        val text = HttpClientFactory.getString(FM_API)
        val root = json.parseToJsonElement(text).jsonObject
        val arr = root["data"]?.jsonArray ?: emptyList()
        return arr.mapNotNull { el ->
            val o = el.jsonObject
            val name = o["name"]?.jsonPrimitive?.content ?: return@mapNotNull null
            val cat = Category.fromId(o["tag"]?.jsonPrimitive?.contentOrNull)
            val versions = o["mc_versions"]?.jsonArray?.map { it.jsonPrimitive.content } ?: emptyList()
            Core(
                name = name, category = cat,
                icon = CoreIcons.forCore(name, cat),
                homepage = o["homepage"]?.jsonPrimitive?.contentOrNull,
                recommended = o["recommend"]?.jsonPrimitive?.contentOrNull?.toBoolean() ?: false,
                source = Source.FASTMIRROR, mcVersions = versions,
            )
        }
    }

    /** BMCLAPI 格式：只有原版，版本从 version_manifest 拿。 */
    private suspend fun listBmclCores(): List<Core> = listOf(
        Core(
            name = "Vanilla", category = Category.VANILLA,
            icon = CoreIcons.forCore("Vanilla", Category.VANILLA),
            source = Source.BMCLAPI, mcVersions = listBmclVersions(), recommended = true,
        ),
    )

    /** PaperMC 格式：v3 projects 接口，项目一个（Paper），版本从项目元数据拿。 */
    private suspend fun listPaperCores(): List<Core> {
        val versions = listPaperVersions("Paper")
        return listOf(
            Core(
                name = "Paper", category = Category.PURE,
                icon = CoreIcons.forCore("Paper", Category.PURE),
                source = Source.PAPERMC, mcVersions = versions, recommended = true,
            ),
        )
    }

    /** 2) 列某核心的 MC 版本（带图标）。 */
    suspend fun listVersions(core: Core): List<Version> {
        val versions = when {
            core.mcVersions.isNotEmpty() -> core.mcVersions // 三个源列核心时已带版本，直接用
            core.source == Source.PAPERMC -> try {
                listPaperVersions(core.name)
            } catch (t: Throwable) {
                listBmclVersions()
            }
            else -> listBmclVersions()
        }
        return versions.map { v ->
            Version(
                core = core.name,
                mcVersion = v,
                icon = CoreIcons.forVersion(v),
                isRelease = isRelease(v),
                source = core.source,
            )
        }
    }

    /** PaperMC v3 版本列表：versions 是 {分组:[版本]} 字典，展平成新→旧。 */
    private suspend fun listPaperVersions(core: String): List<String> {
        val project = core.lowercase()
        val text = HttpClientFactory.getString("$PAPERMC_API/projects/$project")
        val versions = json.parseToJsonElement(text).jsonObject["versions"]?.jsonObject
            ?: throw ServerException(ErrorCode.NOT_FOUND, "PaperMC 项目无版本列表: $project")
        return versions.values.flatMap { group ->
            group.jsonArray.map { it.jsonPrimitive.content }
        }.take(80)
    }

    /** 3) 列某核心某版本的构建。FastMirror/PaperMC 有构建列表；BMCL 只有原版 release 一个。 */
    suspend fun listBuilds(core: Core, mcVersion: String): List<Build> = when (core.source) {
        Source.BMCLAPI -> listOf(Build(core.name, mcVersion, "release", null, null, Source.BMCLAPI))
        Source.PAPERMC -> listPaperBuilds(core.name, mcVersion)
        Source.FASTMIRROR -> listFastBuilds(core.name, mcVersion)
    }

    /** FastMirror 构建列表。 */
    private suspend fun listFastBuilds(core: String, mcVersion: String): List<Build> {
        val url = "$FM_API/$core/$mcVersion?offset=0&limit=50"
        val text = HttpClientFactory.getString(url)
        val root = json.parseToJsonElement(text).jsonObject
        val arr = root["data"]?.jsonObject?.get("builds")?.jsonArray ?: emptyList()
        return arr.mapNotNull { el ->
            val o = el.jsonObject
            val build = o["core_version"]?.jsonPrimitive?.content ?: return@mapNotNull null
            Build(
                core = core, mcVersion = mcVersion, build = build,
                sha1 = o["sha1"]?.jsonPrimitive?.contentOrNull,
                updateTime = o["update_time"]?.jsonPrimitive?.contentOrNull,
                source = Source.FASTMIRROR,
            )
        }
    }

    /**
     * PaperMC v3 (Fill) 构建列表：返回降序数组，id 是构建号，
     * 直链在 downloads["server:default"].url。这里先存 build id，resolve 时再取直链。
     */
    private suspend fun listPaperBuilds(core: String, mcVersion: String): List<Build> {
        val project = core.lowercase()
        val url = "$PAPERMC_API/projects/$project/versions/$mcVersion/builds?limit=50"
        val text = HttpClientFactory.getString(url)
        val arr = json.parseToJsonElement(text).jsonArray
        return arr.mapNotNull { el ->
            val o = el.jsonObject
            val id = o["id"]?.jsonPrimitive?.content ?: return@mapNotNull null
            // v3 直接给了 server:default 的下载 url，我们把它放在 sha1 之外的字段不合适，
            // 因此 resolve 时按 build id 重新查；这里只存 id/time。
            Build(
                core = core, mcVersion = mcVersion, build = id,
                sha1 = null,
                updateTime = o["time"]?.jsonPrimitive?.contentOrNull,
                source = Source.PAPERMC,
            )
        }
    }

    /** 4) 解析用户所选构建的下载地址。 */
    open suspend fun resolve(build: Build): Artifact = when (build.source) {
        Source.BMCLAPI -> {
            // 原版 server.jar：从 BMCL 的 manifest 找 sha1，再拼镜像直链
            val artifact = resolveVanillaFromBmcl(build.mcVersion, json)
            Artifact(
                url = artifact.url,
                sha1 = artifact.sha1,
                fileName = "server-${build.mcVersion}.jar",
                core = build.core, mcVersion = build.mcVersion, build = build.build,
                source = Source.BMCLAPI,
            )
        }
        Source.PAPERMC -> {
            // PaperMC v3：按 build id 查 downloads["server:default"].url
            val project = build.core.lowercase()
            val url = "$PAPERMC_API/projects/$project/versions/${build.mcVersion}/builds/${build.build}"
            val text = HttpClientFactory.getString(url)
            val o = json.parseToJsonElement(text).jsonObject
            val dl = o["downloads"]?.jsonObject?.get("server:default")?.jsonObject
                ?: throw ServerException(ErrorCode.NOT_FOUND, "PaperMC 构建缺少下载项: $url")
            val downloadUrl = dl["url"]?.jsonPrimitive?.content
                ?: throw ServerException(ErrorCode.NOT_FOUND, "PaperMC 构建缺少下载直链")
            val sha1 = dl["checksums"]?.jsonObject?.get("sha1")?.jsonPrimitive?.contentOrNull
            Artifact(
                url = downloadUrl, sha1 = sha1,
                fileName = "${build.core}-${build.mcVersion}-${build.build}.jar",
                core = build.core, mcVersion = build.mcVersion, build = build.build,
                source = Source.PAPERMC,
            )
        }
        Source.FASTMIRROR -> Artifact(
            url = "$FM_DOWNLOAD/${build.core}/${build.mcVersion}/${build.build}",
            sha1 = build.sha1,
            fileName = "${build.core}-${build.mcVersion}-${build.build}.jar",
            core = build.core, mcVersion = build.mcVersion, build = build.build,
            source = Source.FASTMIRROR,
        )
    }

    /** 下载产物到目录，校验 sha1。 */
    suspend fun download(artifact: Artifact, destDir: String, onProgress: (DownloadProgress) -> Unit): String {
        Platform.mkdirs(destDir)
        val dest = "$destDir/${artifact.fileName}"
        HttpClientFactory.download(artifact.url, dest, onProgress)
        artifact.sha1?.let { expected ->
            val actual = Platform.sha1Of(dest)
            if (!expected.equals(actual, ignoreCase = true)) {
                Platform.delete(dest)
                throw ServerException(ErrorCode.CHECKSUM_MISMATCH, "核心校验失败: 期望 $expected, 实际 $actual")
            }
        }
        return dest
    }

    private suspend fun listBmclVersions(): List<String> {
        val text = try {
            HttpClientFactory.getString("$BMCL_HOST/mc/game/version_manifest_v2.json")
        } catch (e: Exception) {
            HttpClientFactory.getString(MOJANG_MANIFEST_FALLBACK)
        }
        val root = json.parseToJsonElement(text).jsonObject
        return root["versions"]?.jsonArray?.map { it.jsonObject["id"]?.jsonPrimitive?.content ?: "" }
            ?.filter { it.isNotBlank() }?.take(60) ?: emptyList()
    }

    private suspend fun resolveVanillaFromBmcl(
        version: String,
        j: kotlinx.serialization.json.Json,
    ): CoreDownloader.CoreArtifact {
        val manifestText = HttpClientFactory.getString("$BMCL_HOST/mc/game/version_manifest_v2.json")
        val manifest = j.decodeFromString<MojangManifestRef>(manifestText)
        val entry = manifest.versions.firstOrNull { it.id == version }
            ?: throw ServerException(ErrorCode.NOT_FOUND, "版本不存在: $version")
        val verText = HttpClientFactory.getString(entry.url)
        val ver = j.decodeFromString<MojangVersionRef>(verText)
        val server = ver.downloads?.server
            ?: throw ServerException(ErrorCode.NOT_FOUND, "版本 $version 无 server 下载项")
        // 把官方 piston-data 换成 BMCL 镜像
        val mirror = server.url.replace("https://piston-data.mojang.com", BMCL_HOST)
        return CoreDownloader.CoreArtifact(mirror, server.sha1, "server.jar", version, CoreType.VANILLA)
    }

    private fun isRelease(v: String): Boolean =
        v.firstOrNull()?.isDigit() == true && !v.contains('-') && !v.contains('w')
}

// BMCL manifest 精简 DTO（不与 CoreDownloader 的私有 DTO 冲突）
@Serializable private data class MojangManifestRef(val versions: List<MojangVersionEntryRef>)
@Serializable private data class MojangVersionEntryRef(val id: String, val url: String)
@Serializable private data class MojangVersionRef(val downloads: MojangDownloadsRef?)
@Serializable private data class MojangDownloadsRef(val server: MojangServerRef?)
@Serializable private data class MojangServerRef(val url: String, val sha1: String)

/**
 * 图标映射：返回图标资源文件名（不含扩展名）。
 * 两边 API 都不带图标，所以把各核心的官方图标下载到 core-icons/ 目录，
 * 能拿到官方 logo 的用官方图标；拿不到的用通用图标，并在 [isOfficial] 标注。
 */
object CoreIcons {
    /** 有官方图标的核心（官方 logo 已从官网下载到 core-icons/）。 */
    private val OFFICIAL = setOf("vanilla", "paper", "purpur", "velocity", "forge", "fabric", "sponge")

    fun forCore(name: String, category: CoreCatalog.Category): String = when (name.lowercase()) {
        "vanilla" -> "core_vanilla"
        "paper" -> "core_paper"
        "purpur" -> "core_purpur"
        "velocity" -> "core_velocity"
        "forge" -> "core_forge"
        "fabric" -> "core_fabric"
        "spongeforge", "spongeneo", "spongevanilla" -> "core_sponge"
        else -> when (category) {
            CoreCatalog.Category.PURE -> "core_generic_pure"
            CoreCatalog.Category.MOD -> "core_generic_mod"
            CoreCatalog.Category.PROXY -> "core_generic_proxy"
            CoreCatalog.Category.BEDROCK -> "core_generic_bedrock"
            else -> "core_generic"
        }
    }

    /** 该图标是否为官方 logo。 */
    fun isOfficial(name: String): Boolean = name.lowercase() in OFFICIAL

    fun forVersion(v: String): String = when {
        v.contains("snapshot") || v.contains("pre") || v.contains("rc") -> "ver_snapshot"
        v.matches(Regex("\\d+w\\d+.*")) -> "ver_snapshot"
        v.firstOrNull()?.isDigit() == true -> "ver_release"
        else -> "ver_generic"
    }
}
