package com.example.data

import android.content.Context
import android.util.Log
import androidx.room.*
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Entity(
    tableName = "seen_hashes",
    indices = [Index(value = ["hash"], unique = true)]
)
data class SeenHashEntity(
    /** SHA-256 hex of the normalized mnemonic. */
    @PrimaryKey val hash: String,
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "valid_phrases",
    indices = [Index(value = ["phrase"], unique = true)]
)
data class ValidPhraseEntity(
    @PrimaryKey val phrase: String,
    val createdAt: Long = System.currentTimeMillis()
)

@Dao
interface PhraseDao {
    @Query("SELECT EXISTS(SELECT 1 FROM seen_hashes WHERE hash = :hash LIMIT 1)")
    suspend fun isHashSeen(hash: String): Boolean

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertHash(entity: SeenHashEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertHashes(entities: List<SeenHashEntity>): List<Long>

    @Query("SELECT COUNT(*) FROM seen_hashes")
    suspend fun seenCount(): Long

    @Query("SELECT EXISTS(SELECT 1 FROM valid_phrases WHERE phrase = :phrase LIMIT 1)")
    suspend fun isValidPhraseExists(phrase: String): Boolean

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertValidPhrase(entity: ValidPhraseEntity): Long

    @Query("SELECT phrase FROM valid_phrases ORDER BY createdAt ASC")
    suspend fun getAllValidPhrases(): List<String>

    @Query("SELECT COUNT(*) FROM valid_phrases")
    suspend fun validCount(): Long

    @Query("DELETE FROM valid_phrases WHERE phrase = :phrase")
    suspend fun deleteValidPhrase(phrase: String): Int

    @Query("DELETE FROM seen_hashes")
    suspend fun clearSeenHashes(): Int

    @Query("DELETE FROM valid_phrases")
    suspend fun clearValidPhrases(): Int
}

@Database(
    entities = [SeenHashEntity::class, ValidPhraseEntity::class],
    version = 3,
    exportSchema = false
)
abstract class PhraseDatabase : RoomDatabase() {
    abstract fun phraseDao(): PhraseDao

    companion object {
        private const val TAG = "PhraseDatabase"

        /** v1 Long hash → v2 String hash: table rebuilt. */
        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("DROP TABLE IF EXISTS seen_hashes")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS seen_hashes (hash TEXT NOT NULL PRIMARY KEY)"
                )
            }
        }

        /** v2 → v3: add createdAt + indices. */
        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                try {
                    db.execSQL("ALTER TABLE seen_hashes ADD COLUMN createdAt INTEGER NOT NULL DEFAULT 0")
                } catch (e: Exception) {
                    Log.w(TAG, "seen_hashes createdAt: ${e.message}")
                }
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_seen_hashes_hash ON seen_hashes(hash)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_valid_phrases_phrase ON valid_phrases(phrase)")
            }
        }

        @Volatile
        private var INSTANCE: PhraseDatabase? = null

        fun getInstance(context: Context): PhraseDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: try {
                    Room.databaseBuilder(
                        context.applicationContext,
                        PhraseDatabase::class.java,
                        "phrase_recovery.db"
                    )
                        .addMigrations(MIGRATION_1_2, MIGRATION_2_3)
                        .fallbackToDestructiveMigration()
                        .build()
                        .also { INSTANCE = it }
                } catch (e: Exception) {
                    Log.e(TAG, "DB open failed, recreating", e)
                    context.applicationContext.deleteDatabase("phrase_recovery.db")
                    Room.databaseBuilder(
                        context.applicationContext,
                        PhraseDatabase::class.java,
                        "phrase_recovery.db"
                    )
                        .fallbackToDestructiveMigration()
                        .build()
                        .also { INSTANCE = it }
                }
            }
        }
    }
}
