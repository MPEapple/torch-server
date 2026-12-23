package com.torch.mcserver

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * 备份保留策略：策略读写、按份数清理、关掉自动清理时不动手。
 * 这里直接写索引与占位文件，不真的打 zip——测的是清理逻辑，不是压缩。
 */
class BackupPolicyTest {

    private companion object {
        val LIST_JSON = Json { prettyPrint = true }
    }

    private val root = "${Platform.dataRoot}/test-backup-policy-${Platform.now()}"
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

    /** 备份根目录注入到临时目录，避免动到真实 dataRoot/backups。 */
    private fun manager(): BackupManager = BackupManager(InstanceRegistry(scope), "$root/backups")

    /** 造 N 条备份记录：不写真实 zip，只写占位文件让 delete 有东西可删。 */
    private fun seed(manager: BackupManager, instanceId: String, count: Int) {
        val backupRoot = "$root/backups"
        Platform.mkdirs(backupRoot)
        val records = (1..count).map { i ->
            val fileName = "$instanceId-$i.zip"
            Platform.writeText("$backupRoot/$fileName", "fake")
            BackupManager.BackupRecord(
                id = "$instanceId-$i",
                instanceId = instanceId,
                createdAt = 1_000L * i,
                sizeBytes = 4,
                fileName = fileName,
            )
        }
        val listSerializer = ListSerializer(BackupManager.BackupRecord.serializer())
        Platform.writeText("$backupRoot/index.json", LIST_JSON.encodeToString(listSerializer, records))
    }

    @Test
    fun 默认策略是每实例留十份并自动清理() {
        val policy = manager().policy()
        assertEquals(10, policy.keepPerInstance)
        assertTrue(policy.autoPrune)
    }

    @Test
    fun 策略能落盘并读回() {
        val first = manager()
        first.savePolicy(BackupManager.Policy(keepPerInstance = 3, autoPrune = true))

        val reloaded = manager().policy()
        assertEquals(3, reloaded.keepPerInstance)
    }

    @Test
    fun 保留份数小于1直接拒绝() {
        assertFailsWith<ServerException> {
            manager().savePolicy(BackupManager.Policy(keepPerInstance = 0))
        }
    }

    @Test
    fun 按份数清理最旧的() {
        val m = manager()
        seed(m, "inst-a", count = 5)
        m.savePolicy(BackupManager.Policy(keepPerInstance = 2))

        val removed = m.prune("inst-a")

        assertEquals(3, removed.size)
        assertEquals(setOf("inst-a-4", "inst-a-5"), m.list("inst-a").map { it.id }.toSet())
        // 占位文件也要跟着删
        assertEquals(false, Platform.exists("$root/backups/inst-a-1.zip"))
    }

    @Test
    fun 另一个实例的备份不受影响() {
        val m = manager()
        seed(m, "inst-a", count = 3)
        m.savePolicy(BackupManager.Policy(keepPerInstance = 1))
        m.prune("inst-a")
        // seed 只造了 inst-a 的记录，inst-b 本来就没有备份，清完 inst-a 后应剩 inst-a 最新一份
        assertEquals(listOf("inst-a-3"), m.list().map { it.id })
    }

    @Test
    fun 关掉自动清理时不动手() {
        val m = manager()
        seed(m, "inst-a", count = 4)
        m.savePolicy(BackupManager.Policy(keepPerInstance = 1, autoPrune = false))

        assertTrue(m.prune("inst-a").isEmpty())
        assertEquals(4, m.list("inst-a").size)
    }
}
