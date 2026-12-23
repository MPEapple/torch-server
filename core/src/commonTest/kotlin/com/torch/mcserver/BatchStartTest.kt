package com.torch.mcserver

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 批量启停的失败隔离：一个实例起不来不能拖死整批，失败原因要能落到界面上。
 * 只造 config 不下载核心，启动必然在「核心不存在」处失败——正好用来测失败路径。
 */
class BatchStartTest {

    private val root = "${Platform.dataRoot}/test-batch-${Platform.now()}"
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

    /** 注册表落在临时目录，避免读到其它用例留下的实例。 */
    private fun server(): TorchServer = TorchServer(scope, registry = InstanceRegistry(scope, root))

    private fun instanceConfig(id: String, name: String) = InstanceConfig(
        id = id,
        name = name,
        version = "1.20.1",
        coreType = CoreType.PAPER,
        // 同批实例端口必须不同，否则会被注册表的端口预检挡掉
        port = 25600 + id.hashCode().mod(200),
    )

    @Test
    fun 空列表时批量启动返回空() {
        assertTrue(server().startAll().isEmpty())
        assertTrue(server().stopAll().isEmpty())
    }

    @Test
    fun 未同意EULA的实例逐条报EULA且整批不中断() {
        val s = server()
        s.registry.create(instanceConfig("batch-a", "甲服"))
        s.registry.create(instanceConfig("batch-b", "乙服"))

        val results = s.startAll()

        assertEquals(2, results.size)
        assertFalse(results.any { it.ok })
        assertTrue(results.all { it.error?.contains("EULA") == true }, results.toString())
    }

    @Test
    fun 同意EULA后缺核心报核心不存在() {
        val s = server()
        val inst = s.registry.create(instanceConfig("batch-c", "丙服"))
        inst.properties.acceptEula()

        val result = s.startAll().single()

        assertFalse(result.ok)
        assertTrue(result.error?.contains("核心不存在") == true, result.error.orEmpty())
    }

    @Test
    fun 批量停止对已停止实例是幂等的() {
        val s = server()
        s.registry.create(instanceConfig("batch-d", "丁服"))

        val results = s.stopAll()

        // 已停止的实例 stop 不抛异常，按成功计
        assertEquals(1, results.size)
        assertTrue(results.single().ok, results.toString())
    }
}
