package com.tripreel.core.data.db

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.lang.reflect.Proxy
import java.sql.Connection
import java.sql.DriverManager
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * 迁移跑在真 SQLite 上（JVM，不需要设备）。没有 destructive 兜底，迁移后的结构与 Room 期望差一列
 * 就是全体老用户升级即崩，所以直接拿 Room 导出的 schema 逐表比对。
 */
class MigrationTest {

    private fun open(version: Int): Connection {
        val c = DriverManager.getConnection("jdbc:sqlite::memory:")
        val file = File("schemas/com.tripreel.core.data.db.TripDatabase/$version.json")
        Json.parseToJsonElement(file.readText()).jsonObject["database"]!!.jsonObject["entities"]!!.jsonArray.forEach { e ->
            val table = e.jsonObject["tableName"]!!.jsonPrimitive.content
            fun run(sql: String) = c.exec(sql.replace("\${TABLE_NAME}", table))
            run(e.jsonObject["createSql"]!!.jsonPrimitive.content)
            e.jsonObject["indices"]?.jsonArray?.forEach { run(it.jsonObject["createSql"]!!.jsonPrimitive.content) }
        }
        return c
    }

    private fun Connection.exec(sql: String) { createStatement().use { it.execute(sql) } }

    private fun Connection.rows(sql: String): List<List<Any?>> = createStatement().use { st ->
        val rs = st.executeQuery(sql)
        buildList { while (rs.next()) add((1..rs.metaData.columnCount).map { rs.getObject(it) }) }
    }

    private fun Connection.migrate(by: Migration = TripDatabase.MIG_7_8) {
        val db = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(SupportSQLiteDatabase::class.java)) { _, m, args ->
            check(m.name == "execSQL" && args.size == 1) { "测试适配器只支持 execSQL(String)" }
            exec(args[0] as String)
        } as SupportSQLiteDatabase
        by.migrate(db)
    }

    private fun Connection.structure(): Map<String, Any> =
        rows("SELECT name FROM sqlite_master WHERE type='table'").map { it[0] as String }.associateWith { t ->
            listOf(
                rows("PRAGMA table_info(`$t`)").map { it.drop(1) }.sortedBy { it[0] as String }, // 列序无关
                rows("PRAGMA foreign_key_list(`$t`)"),
                rows("PRAGMA index_list(`$t`)").map { it[1] as String }.filterNot { it.startsWith("sqlite_") }.sorted(),
            )
        }

    private val children = listOf("days", "stops", "legs", "media", "packing", "expenses", "payments")

    private fun Connection.insertRow(table: String, id: String, tripId: String?) {
        // 只填 NOT NULL 列：值按类型给，外加 id / tripId
        val cols = rows("PRAGMA table_info(`$table`)").filter { it[3] == 1 || it[1] == "id" }
        val values = cols.map { c ->
            when {
                c[1] == "id" -> "'$id'"
                c[1] == "tripId" -> "'$tripId'"
                c[2] == "TEXT" -> "'x'"
                else -> "1"
            }
        }
        exec("INSERT INTO `$table` (${cols.joinToString { "`${it[1]}`" }}) VALUES (${values.joinToString()})")
    }

    @Test
    fun `v7 升 v8 后的结构与 Room 期望一致`() {
        val migrated = open(7).apply { migrate() }
        assertEquals(open(8).structure(), migrated.structure())
    }

    @Test
    fun `v8 升 v9 后的结构与 Room 期望一致`() {
        val migrated = open(8).apply { migrate(TripDatabase.MIG_8_9) }
        assertEquals(open(9).structure(), migrated.structure())
    }

    @Test
    fun `升级保留在册行程的数据，清掉已删行程留下的孤儿`() {
        val c = open(7)
        c.insertRow("trips", "t1", null)
        children.forEach { c.insertRow(it, "$it-1", "t1"); c.insertRow(it, "$it-orphan", "deleted") }
        c.migrate()
        children.forEach { assertEquals(listOf(listOf<Any?>("$it-1")), c.rows("SELECT id FROM `$it`"), it) }
    }

    @Test
    fun `升级后删行程，子表与设置一起清空`() {
        val c = open(7)
        c.insertRow("trips", "t1", null)
        children.forEach { c.insertRow(it, "$it-1", "t1") }
        c.migrate()
        c.exec("PRAGMA foreign_keys = ON")
        c.exec("INSERT INTO trip_settings VALUES ('t1', '我', 0, '', '')")
        c.exec("DELETE FROM trips WHERE id = 't1'")
        (children + "trip_settings").forEach { assertEquals(emptyList(), c.rows("SELECT * FROM `$it`"), it) }
    }
}
