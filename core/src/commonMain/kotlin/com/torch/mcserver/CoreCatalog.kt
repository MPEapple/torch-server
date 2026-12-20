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
class CoreCatalog(
    private val json: kotlinx.serialization.json.Json = CoreDownloader.DEFAULT_JSON,
) {
    /** 数据源。 */
    enum class Source(val label: String) {
        FASTMIRROR("FastMirror"),
        BMCLAPI("BMCLAPI"),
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
    }

    /** 1) 列核心：FastMirror 优先，失败回退 BMCL 的原版核心。 */
    suspend fun listCores(): List<Core> {
        val fast = try {
            val text = HttpClientFactory.getString(FM_API)
            val root = json.parseToJsonElement(text).jsonObject
            val arr = root["data"]?.jsonArray ?: emptyList()
            arr.mapNotNull { el ->
                val o = el.jsonObject
                val name = o["name"]?.jsonPrimitive?.content ?: return@mapNotNull null
                val cat = Category.fromId(o["tag"]?.jsonPrimitive?.contentOrNull)
                val versions = o["mc_versions"]?.jsonArray?.map { it.jsonPrimitive.content } ?: emptyList()
                Core(
                    name = name,
                    category = cat,
                    icon = CoreIcons.forCore(name, cat),
                    homepage = o["homepage"]?.jsonPrimitive?.contentOrNull,
                    recommended = o["recommend"]?.jsonPrimitive?.contentOrNull?.toBoolean() ?: false,
                    source = Source.FASTMIRROR,
                    mcVersions = versions,
                )
            }
        } catch (e: Exception) {
            emptyList() // 源不可用时回退，不吞：这里是有意降级，下面会给 BMCL 核心
        }
        if (fast.isNotEmpty()) return fast
        // BMCL 兜底：只提供原版核心
        return listOf(
            Core(
                name = "Vanilla",
                category = Category.VANILLA,
                icon = CoreIcons.forCore("Vanilla", Category.VANILLA),
                source = Source.BMCLAPI,
                mcVersions = listBmclVersions(),
            ),
        )
    }

    /** 2) 列某核心的 MC 版本（带图标）。 */
    suspend fun listVersions(core: Core): List<Version> {
        val versions = if (core.source == Source.FASTMIRROR && core.mcVersions.isNotEmpty()) {
            core.mcVersions
        } else {
            listBmclVersions()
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

    /** 3) 列某核心某版本的构建。FastMirror 有构建列表；BMCL 只有原版 release 一个。 */
    suspend fun listBuilds(core: Core, mcVersion: String): List<Build> {
        if (core.source == Source.BMCLAPI) {
            return listOf(
                Build(core.name, mcVersion, "release", null, null, Source.BMCLAPI),
            )
        }
        val url = "$FM_API/${core.name}/$mcVersion?offset=0&limit=50"
        val text = HttpClientFactory.getString(url)
        val root = json.parseToJsonElement(text).jsonObject
        val arr = root["data"]?.jsonObject?.get("builds")?.jsonArray ?: emptyList()
        return arr.mapNotNull { el ->
            val o = el.jsonObject
            val build = o["core_version"]?.jsonPrimitive?.content ?: return@mapNotNull null
            Build(
                core = core.name,
                mcVersion = mcVersion,
                build = build,
                sha1 = o["sha1"]?.jsonPrimitive?.contentOrNull,
                updateTime = o["update_time"]?.jsonPrimitive?.contentOrNull,
                source = Source.FASTMIRROR,
            )
        }
    }

    /** 4) 解析用户所选构建的下载地址。 */
    suspend fun resolve(build: Build): Artifact {
        if (build.source == Source.BMCLAPI) {
            // 原版 server.jar：从 BMCL 的 manifest 找 sha1，再拼镜像直链
            val artifact = CoreDownloader.DEFAULT_JSON.let { j ->
                // 复用 CoreDownloader 的原版解析，但强制走 BMCL manifest
                resolveVanillaFromBmcl(build.mcVersion, j)
            }
            return Artifact(
                url = artifact.url,
                sha1 = artifact.sha1,
                fileName = "server-${build.mcVersion}.jar",
                core = build.core,
                mcVersion = build.mcVersion,
                build = build.build,
                source = Source.BMCLAPI,
            )
        }
        val url = "$FM_DOWNLOAD/${build.core}/${build.mcVersion}/${build.build}"
        return Artifact(
            url = url,
            sha1 = build.sha1,
            fileName = "${build.core}-${build.mcVersion}-${build.build}.jar",
            core = build.core,
            mcVersion = build.mcVersion,
            build = build.build,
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

    private suspend fun resolveVanillaFromBmcl(version: String, j: kotlinx.serialization.json.Json): CoreDownloader.CoreArtifact {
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
