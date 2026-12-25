package com.neatcode.tabgreater.core.data.db

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.lang.reflect.Proxy

/**
 * The exported Room schema is the contract the migrations are written against. Full SQLite
 * upgrade execution from v1 through v7 is verified by `DatabaseMigrationTest` using Room's
 * `MigrationTestHelper`; this JVM test additionally pins each exported schema JSON and verifies
 * every explicit migration step matches its target schema contract.
 */
class DatabaseSchemaTest {

    /** Gradle runs Android unit tests with the module directory as the working directory. */
    private val schemaDir = File("schemas/${TabGreaterDatabase::class.java.name}")

    private fun schema(version: Int): JsonObject {
        val file = File(schemaDir, "$version.json")
        assertTrue("missing exported schema ${file.absolutePath}", file.isFile)
        return Json.parseToJsonElement(file.readText()).jsonObject.getValue("database").jsonObject
    }

    private fun JsonObject.entity(table: String): JsonObject? =
        getValue("entities").jsonArray.map { it.jsonObject }
            .firstOrNull { it.getValue("tableName").jsonPrimitive.content == table }

    private fun JsonObject.tableNames(): List<String> =
        getValue("entities").jsonArray.map { it.jsonObject.getValue("tableName").jsonPrimitive.content }

    private fun JsonObject.createSql(table: String): String =
        getValue("createSql").jsonPrimitive.content.replace(TABLE_NAME_PLACEHOLDER, table)

    /** What Room's schema validation compares per column: affinity, `NOT NULL` and the default. */
    private data class Column(val affinity: String, val notNull: Boolean, val defaultValue: String?)

    private fun JsonObject.columns(): Map<String, Column> =
        getValue("fields").jsonArray.map { it.jsonObject }.associate {
            it.getValue("columnName").jsonPrimitive.content to Column(
                affinity = it.getValue("affinity").jsonPrimitive.content,
                notNull = it["notNull"]?.jsonPrimitive?.boolean ?: false,
                defaultValue = it["defaultValue"]?.jsonPrimitive?.content,
            )
        }

    private fun JsonObject.indexNames(): Set<String> =
        getValue("indices").jsonArray.map { it.jsonObject.getValue("name").jsonPrimitive.content }.toSet()

    /** Runs [migration] against a stand-in database that only records the SQL it executes. */
    private fun executedSql(migration: Migration): List<String> {
        val executed = mutableListOf<String>()
        val db = Proxy.newProxyInstance(
            SupportSQLiteDatabase::class.java.classLoader,
            arrayOf(SupportSQLiteDatabase::class.java),
        ) { _, method, args ->
            check(method.name == "execSQL" && args?.size == 1) { "unexpected call ${method.name}" }
            executed += args[0] as String
            null
        } as SupportSQLiteDatabase
        migration.migrate(db)
        return executed
    }

    @Test
    fun `version 2 is exported and holds chart_drawings with its three columns`() {
        val v2 = schema(2)
        assertEquals(2, v2.getValue("version").jsonPrimitive.int)
        val drawings = v2.entity(ChartDrawingEntity.TABLE) ?: error("chart_drawings missing from 2.json")

        val columns = drawings.getValue("fields").jsonArray.map { it.jsonObject }.associate {
            it.getValue("columnName").jsonPrimitive.content to
                (it.getValue("affinity").jsonPrimitive.content to it.getValue("notNull").jsonPrimitive.content)
        }
        assertEquals(
            mapOf(
                "market_key" to ("TEXT" to "true"),
                "drawings" to ("TEXT" to "true"),
                "updated_at" to ("INTEGER" to "true"),
            ),
            columns,
        )
        val primaryKey = drawings.getValue("primaryKey").jsonObject.getValue("columnNames").jsonArray
            .map { it.jsonPrimitive.content }
        assertEquals(listOf("market_key"), primaryKey)
    }

    @Test
    fun `the 1 to 2 migration creates the table exactly as Room expects it`() {
        val createSql = schema(2).entity(ChartDrawingEntity.TABLE)!!.getValue("createSql").jsonPrimitive.content
            .replace(TABLE_NAME_PLACEHOLDER, ChartDrawingEntity.TABLE)
        assertEquals(createSql, DatabaseMigrations.CREATE_CHART_DRAWINGS)
        assertEquals(1, DatabaseMigrations.MIGRATION_1_2.startVersion)
        assertEquals(2, DatabaseMigrations.MIGRATION_1_2.endVersion)
    }

    @Test
    fun `version 1 has no drawings table and every v1 table survives into v2 unchanged`() {
        val v1 = schema(1)
        val v2 = schema(2)
        assertNull(v1.entity(ChartDrawingEntity.TABLE))
        v1.getValue("entities").jsonArray.map { it.jsonObject }.forEach { old ->
            val table = old.getValue("tableName").jsonPrimitive.content
            val new = v2.entity(table) ?: error("$table dropped in v2")
            assertEquals("$table changed between v1 and v2", old.getValue("createSql"), new.getValue("createSql"))
            assertEquals("$table indices changed", old["indices"], new["indices"])
        }
    }

    @Test
    fun `version 3 adds the asset class and the underlying to markets and nothing else`() {
        val v2 = schema(2).entity(MARKETS) ?: error("markets missing from 2.json")
        val v3 = schema(3).entity(MARKETS) ?: error("markets missing from 3.json")
        assertEquals(3, schema(3).getValue("version").jsonPrimitive.int)

        val columns = v3.columns()
        assertEquals(Column("TEXT", notNull = true, defaultValue = "'crypto'"), columns["asset_class"])
        assertEquals(Column("TEXT", notNull = false, defaultValue = null), columns["underlying"])
        assertEquals(v2.columns(), columns - "asset_class" - "underlying")
        assertEquals("markets indices changed", v2["indices"], v3["indices"])
        assertEquals(v2["primaryKey"], v3["primaryKey"])
    }

    @Test
    fun `the 2 to 3 migration adds the columns exactly as Room declares them`() {
        // Room creates a fresh v3 table with the two definitions appended to the v2 ones, so the
        // ALTERs below leave an upgraded table identical to it, the 'crypto' default included,
        // which Room's validation compares because the entity declares it.
        val appended = ", ${DatabaseMigrations.MARKETS_ASSET_CLASS_COLUMN}, ${DatabaseMigrations.MARKETS_UNDERLYING_COLUMN}"
        val v2 = schema(2).entity(MARKETS)!!.createSql(MARKETS)
        assertEquals(
            v2.replace(", PRIMARY KEY(", "$appended, PRIMARY KEY("),
            schema(3).entity(MARKETS)!!.createSql(MARKETS),
        )
        assertEquals(
            listOf(
                "ALTER TABLE markets ADD COLUMN ${DatabaseMigrations.MARKETS_ASSET_CLASS_COLUMN}",
                "ALTER TABLE markets ADD COLUMN ${DatabaseMigrations.MARKETS_UNDERLYING_COLUMN}",
                // Re-opens the 24 h freshness gate, so the catalogue is classified on the next refresh.
                "UPDATE markets SET updated_at = 0",
            ),
            executedSql(DatabaseMigrations.MIGRATION_2_3),
        )
        assertEquals(2, DatabaseMigrations.MIGRATION_2_3.startVersion)
        assertEquals(3, DatabaseMigrations.MIGRATION_2_3.endVersion)
    }

    @Test
    fun `every other v2 table survives into v3 unchanged`() {
        val v2 = schema(2)
        val v3 = schema(3)
        val tables = v2.tableNames()
        assertEquals(tables, v3.tableNames())
        for (table in tables - MARKETS) {
            assertEquals("$table changed between v2 and v3", v2.entity(table), v3.entity(table))
        }
    }

    @Test
    fun `version 4 appends category and searchable event metadata to markets`() {
        val v3 = schema(3).entity(MARKETS) ?: error("markets missing from 3.json")
        val v4 = schema(4).entity(MARKETS) ?: error("markets missing from 4.json")
        assertEquals(4, schema(4).getValue("version").jsonPrimitive.int)

        val columns = v4.columns()
        assertEquals(Column("TEXT", notNull = true, defaultValue = "'crypto'"), columns["category"])
        assertEquals(Column("TEXT", notNull = true, defaultValue = "'spot'"), columns["instrument_kind"])
        listOf("display_name", "description", "unit", "venue", "event_id", "outcome_id", "outcome_side")
            .forEach { assertEquals(Column("TEXT", notNull = false, defaultValue = null), columns[it]) }
        assertEquals(Column("INTEGER", notNull = false, defaultValue = null), columns["expires_at"])
        val added = setOf(
            "category", "instrument_kind", "display_name", "description", "unit", "venue",
            "event_id", "outcome_id", "outcome_side", "expires_at",
        )
        assertEquals(v3.columns(), columns - added)
        assertEquals(v3.indexNames() + setOf("index_markets_category", "index_markets_instrument_kind"), v4.indexNames())
        assertEquals(v3["primaryKey"], v4["primaryKey"])

        val appended = listOf(
            DatabaseMigrations.MARKETS_CATEGORY_COLUMN,
            DatabaseMigrations.MARKETS_INSTRUMENT_KIND_COLUMN,
            DatabaseMigrations.MARKETS_DISPLAY_NAME_COLUMN,
            DatabaseMigrations.MARKETS_DESCRIPTION_COLUMN,
            DatabaseMigrations.MARKETS_UNIT_COLUMN,
            DatabaseMigrations.MARKETS_VENUE_COLUMN,
            DatabaseMigrations.MARKETS_EVENT_ID_COLUMN,
            DatabaseMigrations.MARKETS_OUTCOME_ID_COLUMN,
            DatabaseMigrations.MARKETS_OUTCOME_SIDE_COLUMN,
            DatabaseMigrations.MARKETS_EXPIRES_AT_COLUMN,
        ).joinToString(", ")
        assertEquals(
            v3.createSql(MARKETS).replace(", PRIMARY KEY(", ", $appended, PRIMARY KEY("),
            v4.createSql(MARKETS),
        )
    }

    @Test
    fun `the 3 to 4 migration matches the new columns and classifies cached legacy instruments`() {
        val columns = listOf(
            DatabaseMigrations.MARKETS_CATEGORY_COLUMN,
            DatabaseMigrations.MARKETS_INSTRUMENT_KIND_COLUMN,
            DatabaseMigrations.MARKETS_DISPLAY_NAME_COLUMN,
            DatabaseMigrations.MARKETS_DESCRIPTION_COLUMN,
            DatabaseMigrations.MARKETS_UNIT_COLUMN,
            DatabaseMigrations.MARKETS_VENUE_COLUMN,
            DatabaseMigrations.MARKETS_EVENT_ID_COLUMN,
            DatabaseMigrations.MARKETS_OUTCOME_ID_COLUMN,
            DatabaseMigrations.MARKETS_OUTCOME_SIDE_COLUMN,
            DatabaseMigrations.MARKETS_EXPIRES_AT_COLUMN,
        )
        val statements = executedSql(DatabaseMigrations.MIGRATION_3_4)
        assertEquals(
            columns.map { "ALTER TABLE markets ADD COLUMN $it" } +
                listOf(
                    "CREATE INDEX IF NOT EXISTS `index_markets_category` ON `markets` (`category`)",
                    "CREATE INDEX IF NOT EXISTS `index_markets_instrument_kind` ON `markets` (`instrument_kind`)",
                ) + statements.last(),
            statements,
        )
        val classify = statements.last()
        assertEquals("UPDATE markets SET category = 'unclassified', updated_at = 0", classify)
        assertEquals(3, DatabaseMigrations.MIGRATION_3_4.startVersion)
        assertEquals(4, DatabaseMigrations.MIGRATION_3_4.endVersion)
    }

    @Test
    fun `every other v3 table survives into v4 unchanged`() {
        val v3 = schema(3)
        val v4 = schema(4)
        assertEquals(v3.tableNames(), v4.tableNames())
        for (table in v3.tableNames() - MARKETS) {
            assertEquals("$table changed between v3 and v4", v3.entity(table), v4.entity(table))
        }
    }

    @Test
    fun `version 5 appends the recurring outcome family id and lookup index`() {
        val v4 = schema(4).entity(MARKETS) ?: error("markets missing from 4.json")
        val v5 = schema(5).entity(MARKETS) ?: error("markets missing from 5.json")
        assertEquals(5, schema(5).getValue("version").jsonPrimitive.int)

        assertEquals(
            Column("TEXT", notNull = false, defaultValue = null),
            v5.columns()["rollover_series_id"],
        )
        assertEquals(v4.columns(), v5.columns() - "rollover_series_id")
        assertEquals(
            v4.indexNames() + "index_markets_rollover_series_id_outcome_side_expires_at",
            v5.indexNames(),
        )
        assertEquals(v4["primaryKey"], v5["primaryKey"])
        assertEquals(
            v4.createSql(MARKETS).replace(
                ", PRIMARY KEY(",
                ", ${DatabaseMigrations.MARKETS_ROLLOVER_SERIES_ID_COLUMN}, PRIMARY KEY(",
            ),
            v5.createSql(MARKETS),
        )
    }

    @Test
    fun `the 4 to 5 migration matches the fresh schema and invalidates old catalogue rows`() {
        assertEquals(
            listOf(
                "ALTER TABLE markets ADD COLUMN ${DatabaseMigrations.MARKETS_ROLLOVER_SERIES_ID_COLUMN}",
                "CREATE INDEX IF NOT EXISTS `index_markets_rollover_series_id_outcome_side_expires_at` " +
                    "ON `markets` (`rollover_series_id`, `outcome_side`, `expires_at`)",
                "UPDATE markets SET updated_at = 0",
            ),
            executedSql(DatabaseMigrations.MIGRATION_4_5),
        )
        assertEquals(4, DatabaseMigrations.MIGRATION_4_5.startVersion)
        assertEquals(5, DatabaseMigrations.MIGRATION_4_5.endVersion)
    }

    @Test
    fun `every other v4 table survives into v5 unchanged`() {
        val v4 = schema(4)
        val v5 = schema(5)
        assertEquals(v4.tableNames(), v5.tableNames())
        for (table in v4.tableNames() - MARKETS) {
            assertEquals("$table changed between v4 and v5", v4.entity(table), v5.entity(table))
        }
    }

    @Test
    fun `version 7 adds trading_schedule, tradfi_group, and index_price and drops the redundant candle index`() {
        val v6 = schema(6)
        val v7 = schema(7)
        assertEquals(7, v7.getValue("version").jsonPrimitive.int)

        val v6Markets = requireNotNull(v6.entity(MARKETS))
        val v7Markets = requireNotNull(v7.entity(MARKETS))
        assertEquals(
            Column("TEXT", notNull = true, defaultValue = "'ALWAYS_24_7'"),
            v7Markets.columns()["trading_schedule"],
        )
        assertEquals(
            Column("TEXT", notNull = false, defaultValue = null),
            v7Markets.columns()["tradfi_group"],
        )
        assertEquals(v6Markets.columns(), v7Markets.columns() - "trading_schedule" - "tradfi_group")

        val v6Snapshots = requireNotNull(v6.entity("ticker_snapshots"))
        val v7Snapshots = requireNotNull(v7.entity("ticker_snapshots"))
        assertEquals(
            Column("REAL", notNull = false, defaultValue = null),
            v7Snapshots.columns()["index_price"],
        )
        assertEquals(v6Snapshots.columns(), v7Snapshots.columns() - "index_price")

        val v7Candles = requireNotNull(v7.entity("candles"))
        assertNull(v7Candles["indices"])
        assertEquals(6, DatabaseMigrations.MIGRATION_6_7.startVersion)
        assertEquals(7, DatabaseMigrations.MIGRATION_6_7.endVersion)
    }

    @Test
    fun `every version step has a migration`() {
        val migrations = DatabaseMigrations.ALL.toList() + TabGreaterDatabase_Impl().createAutoMigrations(emptyMap())
        val steps = migrations.map { it.startVersion to it.endVersion }.sortedBy { it.first }
        val oldMarkets = requireNotNull(schema(5).entity(MARKETS))
        val newMarkets = requireNotNull(schema(6).entity(MARKETS))
        assertEquals(oldMarkets.columns() - "category", newMarkets.columns())
        assertEquals(oldMarkets.indexNames() - "index_markets_category", newMarkets.indexNames())
        // The newest exported schema is the last migration's target: a version bump without a
        // migration exports a schema this list does not reach.
        val exported = schemaDir.listFiles().orEmpty().mapNotNull { it.name.removeSuffix(".json").toIntOrNull() }.sorted()
        assertEquals(exported.zipWithNext(), steps)
    }

    private companion object {
        const val TABLE_NAME_PLACEHOLDER = "\${TABLE_NAME}"
        const val MARKETS = "markets"
    }
}
