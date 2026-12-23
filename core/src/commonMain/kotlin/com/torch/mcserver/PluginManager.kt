package com.torch.mcserver

/**
 * 单个插件的信息。字段全部来自插件 jar 内的描述文件（plugin.yml / paper-plugin.yml / bungee.yml）。
 *
 * @param fileName 磁盘上的文件名，启用时是 `Xxx.jar`，禁用时是 `Xxx.jar.disabled`
 * @param enabled 是否处于启用状态（由扩展名决定，改扩展名即生效，与 Bukkit/Paper 的行为一致）
 * @param loadError 描述文件读不出来时的原因，非 null 表示这个 jar 不是有效插件
 */
data class PluginInfo(
    val fileName: String,
    val name: String,
    val version: String,
    val main: String?,
    val authors: List<String>,
    val description: String?,
    val apiVersion: String?,
    val enabled: Boolean,
    val sizeBytes: Long,
    val loadError: String? = null,
)

/**
 * 插件目录管理：扫描、安装、启用/禁用、删除。
 *
 * 只读写 `实例目录/plugins`，不解释插件逻辑，也不碰服务端进程；
 * 启用/禁用靠改扩展名（`.jar` ↔ `.jar.disabled`），这样服务端下次启动时自然加载或不加载。
 */
class PluginManager(private val instanceDir: String) {

    val pluginsDir: String get() = "$instanceDir/plugins"

    private fun ensureDir() {
        if (!Platform.exists(pluginsDir)) Platform.mkdirs(pluginsDir)
    }

    /** 列出全部插件，先启用后禁用，各自按名称排序。读不出描述文件的也会列出来并带 loadError。 */
    fun list(): List<PluginInfo> {
        if (!Platform.exists(pluginsDir)) return emptyList()
        return Platform.listChildren(pluginsDir)
            .filter { it.endsWith(".jar") || it.endsWith(".jar.disabled") }
            .mapNotNull { readPlugin("$pluginsDir/$it") }
            .sortedWith(compareByDescending<PluginInfo> { it.enabled }.thenBy { it.name.lowercase() })
    }

    /** 从任意路径的 jar 安装到插件目录。同名文件已存在时覆盖。 */
    fun install(sourceJarPath: String): PluginInfo {
        ensureDir()
        val fileName = sourceJarPath.substringAfterLast('/').substringAfterLast('\\')
        require(fileName.endsWith(".jar", ignoreCase = true)) { "只接受 .jar 插件包" }
        val probe = readPlugin(sourceJarPath, enabled = true)
            ?: throw IllegalArgumentException("不是有效的插件包：缺少 plugin.yml / paper-plugin.yml / bungee.yml")
        if (probe.loadError != null) throw IllegalArgumentException("插件描述文件无法解析：${probe.loadError}")
        val target = "$pluginsDir/$fileName"
        Platform.copy(sourceJarPath, target, overwrite = true)
        return readPlugin(target) ?: probe.copy(fileName = fileName)
    }

    /** 启用或禁用。已处于目标状态时原样返回，不重复改名。 */
    fun setEnabled(fileName: String, enabled: Boolean): PluginInfo {
        val path = "$pluginsDir/$fileName"
        require(Platform.exists(path)) { "插件不存在：$fileName" }
        val base = fileName.removeSuffix(".disabled")
        val targetName = if (enabled) base else "$base.disabled"
        if (targetName != fileName) Platform.rename(path, "$pluginsDir/$targetName")
        return readPlugin("$pluginsDir/$targetName")
            ?: throw IllegalStateException("插件元信息读取失败：$targetName")
    }

    /** 删除插件（启用或禁用状态都可删）。 */
    fun remove(fileName: String): Boolean {
        val path = "$pluginsDir/$fileName"
        if (!Platform.exists(path)) return false
        return Platform.delete(path)
    }

    private fun readPlugin(path: String, enabled: Boolean = !path.endsWith(".disabled")): PluginInfo? {
        val fileName = path.substringAfterLast('/')
        val size = runCatching { Platform.fileSize(path) }.getOrDefault(0L)
        val descriptor = readDescriptor(path)
            ?: return PluginInfo(
                fileName = fileName, name = fileName, version = "?", main = null,
                authors = emptyList(), description = null, apiVersion = null,
                enabled = enabled, sizeBytes = size, loadError = "缺少插件描述文件",
            )
        val name = descriptor["name"] ?: return PluginInfo(
            fileName = fileName, name = fileName, version = "?", main = null,
            authors = emptyList(), description = null, apiVersion = null,
            enabled = enabled, sizeBytes = size, loadError = "描述文件里没有 name",
        )
        return PluginInfo(
            fileName = fileName,
            name = name,
            version = descriptor["version"] ?: "?",
            main = descriptor["main"],
            authors = authorsOf(descriptor),
            description = descriptor["description"],
            apiVersion = descriptor["api-version"],
            enabled = enabled,
            sizeBytes = size,
        )
    }

    /** 依次尝试三种描述文件；Paper 的优先，因为它信息最全。 */
    private fun readDescriptor(jarPath: String): Map<String, String>? {
        for (entry in listOf("paper-plugin.yml", "plugin.yml", "bungee.yml")) {
            val text = runCatching { Platform.readZipEntry(jarPath, entry) }.getOrNull() ?: continue
            return parseFlatYaml(text)
        }
        return null
    }

    /** 作者字段：`author: a`、`authors: [a, b]`、`authors:` 后接 `- a` 块列表三种写法都认。 */
    private fun authorsOf(map: Map<String, String>): List<String> {
        map["authors"]?.let { raw ->
            val v = raw.trim()
            if (v.startsWith("[")) {
                return v.trim('[', ']').split(',').map { it.trim().trim('\'', '"') }.filter { it.isNotEmpty() }
            }
            if (v.contains(',')) return v.split(',').map { it.trim() }.filter { it.isNotEmpty() }
            if (v.isNotEmpty()) return listOf(v)
        }
        return map["author"]?.let { listOf(it.trim()) } ?: emptyList()
    }

    /**
     * 只解析顶层 `键: 值` 的极简 YAML 读取器。
     * 插件描述文件里我们需要的字段都在顶层，没必要为此引入 YAML 依赖；
     * 缩进行（嵌套结构）、注释行、文档分隔符一律跳过。
     */
    internal fun parseFlatYaml(text: String): Map<String, String> {
        val out = mutableMapOf<String, String>()
        var pendingListKey: String? = null
        val listValues = mutableListOf<String>()
        fun flush() {
            val k = pendingListKey ?: return
            if (listValues.isNotEmpty()) out[k] = listValues.joinToString(", ")
            listValues.clear(); pendingListKey = null
        }
        for (raw in text.lineSequence()) {
            val line = raw.trimEnd()
            if (line.isBlank() || line.trimStart().startsWith("#") || line.trim() == "---") continue
            val indented = line.first().isWhitespace()
            val trimmed = line.trim()
            if (indented && trimmed.startsWith("-")) {
                listValues += trimmed.removePrefix("-").trim().trim('\'', '"')
                continue
            }
            if (indented) continue          // 其余嵌套结构不关心
            flush()
            val idx = trimmed.indexOf(':')
            if (idx <= 0) continue
            val key = trimmed.substring(0, idx).trim()
            val value = trimmed.substring(idx + 1).trim().trim('\'', '"')
            if (value.isEmpty()) pendingListKey = key else out[key] = value
        }
        flush()
        return out
    }
}
