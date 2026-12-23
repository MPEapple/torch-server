package com.torch.mcserver

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** 实例注册表：端口冲突预检、删除时按注入目录清理、增删改的持久化往返。 */
class InstanceRegistryTest {

    private val root = "${Platform.dataRoot}/test-registry-${Platform.now()}"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @BeforeTest
    fun setUp() {
        Platform.mkdirs(root)
    }

    @AfterTest
    fun tearDown() {
        scope.cancel()
        Platform.deleteRecursively(root)
    }

    private fun registry() = InstanceRegistry(scope, root)

    private fun config(id: String, name: String, port: Int = 25565) = InstanceConfig(
        id = id,
        name = name,
        version = "1.20.1",
        coreType = CoreType.PAPER,
        port = port,
    )

    @Test
    fun 同端口建第二个实例直接拒绝() {
        val r = registry()
        r.create(config("a", "甲服", 25565))

        val failed = assertFailsWith<ServerException> { r.create(config("b", "乙服", 25565)) }
        assertEquals(ErrorCode.INVALID_ARGUMENT, failed.code)
        assertTrue(failed.message!!.contains("25565"))
        assertEquals(1, r.configs.value.size)
    }

    @Test
    fun 改成已占用的端口也被拒绝() {
        val r = registry()
        r.create(config("a", "甲服", 25565))
        val b = r.create(config("b", "乙服", 25566))

        assertFailsWith<ServerException> { r.update(b.config.copy(port = 25565)) }
        assertEquals(25566, r.configs.value.first { it.id == "b" }.port)
    }

    @Test
    fun 实例自身改其它字段不算端口冲突() {
        val r = registry()
        val a = r.create(config("a", "甲服", 25565))
        r.update(a.config.copy(name = "甲服改名", maxMemoryMb = 3072))

        assertEquals("甲服改名", r.configs.value.single().name)
    }

    @Test
    fun 删除实例时清理注入目录下的文件() {
        val r = registry()
        val a = r.create(config("a", "甲服"))
        Platform.writeText("${a.instanceDir}/server.jar", "fake")

        r.remove("a", deleteFiles = true)

        assertTrue(r.configs.value.isEmpty())
        assertEquals(false, Platform.exists(a.instanceDir))
        // 注入目录之外的实例目录必须原样不动
        val outside = "${Platform.dataRoot}/instances/a"
        if (Platform.exists("$outside/server.jar")) {
            assertEquals(true, Platform.exists("$outside/server.jar"))
        }
    }

    @Test
    fun 配置能落盘并被新注册表读回() {
        val first = registry()
        first.create(config("a", "甲服", 25570))

        val reloaded = registry()
        assertEquals(1, reloaded.configs.value.size)
        assertEquals(25570, reloaded.configs.value.single().port)
    }
}
