package com.torch.mcserver

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 运行时缺陷回归测试：锁死会导致"装不上 / 卡死 / 误启动"的路径。
 */
class RuntimeBugTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** 必定抛异常的下载器，模拟网络中断 / 校验失败。 */
    private class FailingDownloader : CoreDownloader() {
        override suspend fun download(
            url: String,
            sha1: String?,
            destDir: String,
            onProgress: (DownloadProgress) -> Unit,
            jarName: String,
        ): String {
            throw ServerException(ErrorCode.DOWNLOAD_FAILED, "模拟下载失败")
        }
    }

    /** 固定返回产物、不访问网络的目录源。 */
    private class StubCatalog : CoreCatalog() {
        override suspend fun resolve(build: Build): Artifact = Artifact(
            url = "http://localhost/never.jar",
            sha1 = null,
            fileName = "never.jar",
            core = build.core,
            mcVersion = build.mcVersion,
            build = build.build,
            source = build.source,
        )
    }

    @Test
    fun downloadFailureRollsBackInstance() = runBlocking {
        // registry 落到临时目录：否则用例会把实例写进真实 dataRoot，污染后续用例
        val tmp = "${Platform.dataRoot}/test-runtime-${Platform.now()}"
        val server = TorchServer(
            scope,
            downloader = FailingDownloader(),
            catalog = StubCatalog(),
            registry = InstanceRegistry(scope, tmp),
        )
        val build = CoreCatalog.Build(
            core = "paper", mcVersion = "1.21.1", build = "test",
            sha1 = null, updateTime = null, source = CoreCatalog.Source.PAPERMC,
        )
        val name = "rollback${Platform.now()}"
        val slug = name.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').take(20)
        val id = "$slug-1.21.1-paper".lowercase().replace(Regex("[^a-z0-9-]+"), "-")
        assertFailsWith<ServerException> {
            server.installFromBuild(name = name, build = build, javaPath = "/bin/java")
        }
        // 下载失败后不能留下"显示已安装却没有核心"的实例
        assertNull(server.registry.find(id), "下载失败后实例必须回滚")
        assertTrue(server.registry.configs.value.none { it.name == name })
    }

    @Test
    fun defaultJavaContract() {
        // JVM 端有系统 java，未注入 javaPath 时回落可用；Android 端另给明确错误。
        assertEquals("java", Platform.defaultJava())
    }

    @Test
    fun duplicateInstallReturnsExistingWithoutRedownload() = runBlocking {
        // 先手工建一个带 jar 的已装实例，再 install：应直接返回，不触发下载。
        // registry 落到临时目录：否则用例会把实例写进真实 dataRoot，污染后续用例
        val tmp = "${Platform.dataRoot}/test-runtime-${Platform.now()}"
        val server = TorchServer(
            scope,
            downloader = FailingDownloader(),
            catalog = StubCatalog(),
            registry = InstanceRegistry(scope, tmp),
        )
        val build = CoreCatalog.Build(
            core = "paper", mcVersion = "1.21.1", build = "test",
            sha1 = null, updateTime = null, source = CoreCatalog.Source.PAPERMC,
        )
        val name = "dup${Platform.now()}"
        // installFromBuild 的 id = slug(name) + mcVersion + core
        val slug = name.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').take(20)
        val id = "$slug-1.21.1-paper".lowercase().replace(Regex("[^a-z0-9-]+"), "-")
        val inst = server.registry.create(
            InstanceConfig(id = id, name = name, version = "1.21.1",
                coreType = CoreType.PAPER, coreName = "paper")
        )
        Platform.writeText("${inst.instanceDir}/${coreJarName(id)}", "fake-jar")
        val again = server.installFromBuild(name = name, build = build, javaPath = "/bin/java")
        assertNotNull(again)
        assertEquals(id, again.config.id)
        Platform.deleteRecursively(tmp)
        Unit
    }
}
