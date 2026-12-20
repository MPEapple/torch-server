package com.torch.mcserver

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * MC 服务端核心下载器。
 * 支持原版、Paper、Fabric、Forge、NeoForge、基岩版。
 * 每个源都有自己的元数据 API，统一解析成 [CoreArtifact]（URL + sha1 + 文件名）。
 */
class CoreDownloader(
    private val json: Json = DEFAULT_JSON,
) {
    companion object {
        val DEFAULT_JSON = Json {
            ignoreUnknownKeys = true
            isLenient = true
            coerceInputValues = true
        }

        const val MOJANG_MANIFEST = "https://piston-meta.mojang.com/mc/game/version_manifest_v2.json"
        const val PAPER_API = "https://api.papermc.io/v2/projects/paper"
        const val FABRIC_API = "https://meta.fabricmc.net/v2"
        const val FORGE_API = "https://files.minecraftforge.net/net/minecraftforge/forge"
        const val NEOFORGE_API = "https://maven.neoforged.net/api/maven"
    }

    /** 解析出的可下载产物。 */
    data class CoreArtifact(
        val url: String,
        val sha1: String?,
        val fileName: String,
        val version: String,
        val coreType: CoreType,
    )

    /** 列出可安装的 MC 版本（原版 manifest 的版本号，新→旧）。 */
    suspend fun listVanillaVersions(limit: Int = 40): List<String> {
        val text = HttpClientFactory.getString(MOJANG_MANIFEST)
        val manifest = safeDecode<MojangManifest>(text)
        return manifest.versions.map { it.id }.take(limit)
    }

    /** 解析指定版本/核心类型的下载地址。 */
    suspend fun resolve(version: String, coreType: CoreType): CoreArtifact = when (coreType) {
        CoreType.VANILLA -> resolveVanilla(version)
        CoreType.PAPER -> resolvePaper(version)
        CoreType.SPIGOT -> resolveSpigot(version)
        CoreType.FABRIC -> resolveFabric(version)
        CoreType.FORGE -> resolveForge(version)
        CoreType.NEOFORGE -> resolveNeoForge(version)
        CoreType.BEDROCK -> resolveBedrock(version)
    }

    /**
     * 下载核心到目标目录，返回最终 jar 路径；校验 sha1（若提供）。
     * @param jarName 落盘文件名。启动器按 "${config.id}.jar" 找 jar，
     *   所以安装时必须传这个固定名，不能用 artifact.fileName（带 build 号，会变）。
     */
    suspend fun download(
        artifact: CoreArtifact,
        destDir: String,
        onProgress: (DownloadProgress) -> Unit,
        jarName: String = artifact.fileName,
    ): String {
        Platform.mkdirs(destDir)
        val dest = "$destDir/$jarName"
        HttpClientFactory.download(artifact.url, dest, onProgress)
        artifact.sha1?.let { expected ->
            val actual = sha1Of(dest)
            if (!expected.equals(actual, ignoreCase = true)) {
                Platform.delete(dest)
                throw ServerException(
                    ErrorCode.CHECKSUM_MISMATCH,
                    "核心校验失败: 期望 $expected, 实际 $actual",
                )
            }
        }
        return dest
    }

    private suspend fun resolveVanilla(version: String): CoreArtifact {
        val manifestText = HttpClientFactory.getString(MOJANG_MANIFEST)
        val manifest = safeDecode<MojangManifest>(manifestText)
        val entry = manifest.versions.firstOrNull { it.id == version }
            ?: throw ServerException(ErrorCode.NOT_FOUND, "原版版本不存在: $version")
        val verText = HttpClientFactory.getString(entry.url)
        val ver = safeDecode<MojangVersion>(verText)
        val server = ver.downloads?.server
            ?: throw ServerException(ErrorCode.NOT_FOUND, "版本 $version 无 server 下载项")
        return CoreArtifact(server.url, server.sha1, "server.jar", version, CoreType.VANILLA)
    }

    private suspend fun resolvePaper(version: String): CoreArtifact {
        // Paper API: /versions/{v}/builds → 取最新 successful build
        val builds = HttpClientFactory.getString("$PAPER_API/versions/$version/builds")
        val list = safeDecode<PaperBuilds>(builds)
        val build = list.builds?.filter { it.status.equals("success", true) }?.maxByOrNull { it.build }
            ?: throw ServerException(ErrorCode.NOT_FOUND, "Paper 版本 $version 无可用构建")
        val jar = build.downloads?.application
            ?: throw ServerException(ErrorCode.NOT_FOUND, "Paper 构建无 application 下载项")
        return CoreArtifact(jar.url, jar.sha1, jar.name, version, CoreType.PAPER)
    }

    private suspend fun resolveSpigot(version: String): CoreArtifact {
        // Spigot 无官方 API，走 GetBukkit 镜像的直链
        val url = "https://download.getbukkit.org/spigot/spigot-$version.jar"
        return CoreArtifact(url, null, "spigot-$version.jar", version, CoreType.SPIGOT)
    }

    private suspend fun resolveFabric(version: String): CoreArtifact {
        // Fabric loader 元数据：取 stable loader
        val loaders = HttpClientFactory.getString("$FABRIC_API/loaders/game/$version")
        val list = safeDecode<List<FabricLoader>>(loaders)
        val loader = list.firstOrNull { it.stable }
            ?: list.firstOrNull()
            ?: throw ServerException(ErrorCode.NOT_FOUND, "Fabric 无版本 $version 的 loader")
        val url = "https://meta.fabricmc.net/v2/versions/loader/$version/${loader.version}/${loader.build}/server/jar"
        return CoreArtifact(url, null, "fabric-server-$version.jar", version, CoreType.FABRIC)
    }

    private suspend fun resolveForge(version: String): CoreArtifact {
        // Forge 推荐版本通过 promo 元数据解析
        val promos = HttpClientFactory.getString("$FORGE_API/promotions_slim.json")
        val data = safeDecode<ForgePromos>(promos)
        val forgeVer = data.promos?.get("$version-recommended")
            ?: data.promos?.get("$version-latest")
            ?: throw ServerException(ErrorCode.NOT_FOUND, "Forge 无版本 $version 的推荐构建")
        val url = "$FORGE_API/$version-$forgeVer/forge-$version-$forgeVer-installer.jar"
        return CoreArtifact(url, null, "forge-$version-$forgeVer-installer.jar", version, CoreType.FORGE)
    }

    private suspend fun resolveNeoForge(version: String): CoreArtifact {
        val meta = HttpClientFactory.getString("$NEOFORGE_API/releases/latest?release_channel=release")
        val data = safeDecode<NeoForgeLatest>(meta)
        val url = data.downloads?.installer?.url
            ?: throw ServerException(ErrorCode.NOT_FOUND, "NeoForge 无 installer 下载项")
        return CoreArtifact(url, null, "neoforge-installer.jar", version, CoreType.NEOFORGE)
    }

    private suspend fun resolveBedrock(version: String): CoreArtifact {
        // 基岩版服务端为 zip 包
        val url = "https://minecraft.azureedge.net/bin-linux/bedrock-server-$version.zip"
        return CoreArtifact(url, null, "bedrock-server-$version.zip", version, CoreType.BEDROCK)
    }

    private inline fun <reified T> safeDecode(text: String): T = try {
        json.decodeFromString<T>(text)
    } catch (e: Exception) {
        throw ServerException(ErrorCode.NETWORK_ERROR, "元数据解析失败: ${e.message}", e)
    }

    private fun sha1Of(path: String): String = try {
        Platform.sha1Of(path)
    } catch (e: ServerException) {
        throw e
    } catch (e: Exception) {
        throw ServerException(ErrorCode.IO_ERROR, "计算 sha1 失败: ${e.message}", e)
    }
}

// ---- 各源元数据 DTO ----
@Serializable private data class MojangManifest(val versions: List<MojangVersionEntry>)
@Serializable private data class MojangVersionEntry(val id: String, val url: String)
@Serializable private data class MojangVersion(val downloads: MojangDownloads?)
@Serializable private data class MojangDownloads(val server: MojangDownloadItem?)
@Serializable private data class MojangDownloadItem(val url: String, val sha1: String)

@Serializable private data class PaperBuilds(val builds: List<PaperBuild>?)
@Serializable private data class PaperBuild(
    val build: Int,
    val status: String,
    val downloads: PaperDownloads?,
)
@Serializable private data class PaperDownloads(val application: PaperArtifact?)
@Serializable private data class PaperArtifact(val name: String, val url: String, val sha1: String)

@Serializable private data class FabricLoader(
    val version: String,
    val build: Int,
    val stable: Boolean,
)

@Serializable private data class ForgePromos(@SerialName("promos") val promos: Map<String, String>?)
@Serializable private data class NeoForgeLatest(val downloads: NeoForgeDownloads?)
@Serializable private data class NeoForgeDownloads(val installer: NeoForgeArtifact?)
@Serializable private data class NeoForgeArtifact(val url: String)
