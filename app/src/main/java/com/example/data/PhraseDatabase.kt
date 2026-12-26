package com.example.data

import android.content.Context
import androidx.room.*

@Entity(tableName = "seen_hashes")
data class SeenHashEntity(
    /** SHA-256 hex of the full mnemonic phrase (normalized). */
    @PrimaryKey val hash: String
)

@Entity(tableName = "valid_phrases")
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
    suspend fun insertHashes(entities: List<SeenHashEntity>)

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
    suspend fun deleteValidPhrase(phrase: String)
}

@Database(
    entities = [SeenHashEntity::class, ValidPhraseEntity::class],
    version = 2,
    exportSchema = false
)
abstract class PhraseDatabase : RoomDatabase() {
    abstract fun phraseDao(): PhraseDao

    companion object {
        @Volatile
        private var INSTANCE: PhraseDatabase? = null

        fun getInstance(context: Context): PhraseDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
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
