package com.example.easyvoice.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.example.easyvoice.data.model.Activity
import com.example.easyvoice.data.model.Card
import com.example.easyvoice.data.model.CardHistory
import com.example.easyvoice.data.model.Checklist
import com.example.easyvoice.data.model.ChecklistItem

@Database(
    entities = [Card::class, Activity::class, Checklist::class, ChecklistItem::class, CardHistory::class],
    version = 19,
    exportSchema = false
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun appDao(): AppDao
    abstract fun activityDao(): ActivityDao
    abstract fun checklistDao(): ChecklistDao
    abstract fun cardHistoryDao(): CardHistoryDao

    companion object {
        @Volatile
        private var INSTANCE: AppDatabase? = null

        // Migrations should be defined here
        val MIGRATION_17_18 = object : Migration(17, 18) {
            override fun migrate(database: SupportSQLiteDatabase) {
                // Create checklists table
                database.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `checklists` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `cardId` INTEGER NOT NULL,
                        `trelloId` TEXT,
                        `name` TEXT NOT NULL,
                        `isSynced` INTEGER NOT NULL DEFAULT 0,
                        `pendingDelete` INTEGER NOT NULL DEFAULT 0,
                        FOREIGN KEY(`cardId`) REFERENCES `cards`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                """
                )
                database.execSQL("CREATE INDEX IF NOT EXISTS `index_checklists_cardId` ON `checklists` (`cardId`)")
                database.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_checklists_trelloId` ON `checklists` (`trelloId`)")

                // Create checklist_items table
                database.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `checklist_items` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `checklistId` INTEGER NOT NULL,
                        `trelloId` TEXT,
                        `name` TEXT NOT NULL,
                        `state` TEXT NOT NULL DEFAULT 'incomplete',
                        `isSynced` INTEGER NOT NULL DEFAULT 0,
                        `pendingDelete` INTEGER NOT NULL DEFAULT 0,
                        FOREIGN KEY(`checklistId`) REFERENCES `checklists`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                """
                )
                database.execSQL("CREATE INDEX IF NOT EXISTS `index_checklist_items_checklistId` ON `checklist_items` (`checklistId`)")
                database.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_checklist_items_trelloId` ON `checklist_items` (`trelloId`)")
            }
        }

        val MIGRATION_18_19 = object : Migration(18, 19) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `card_history` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `activityId` INTEGER NOT NULL,
                        `cardTrelloId` TEXT,
                        `preChangeStateJson` TEXT NOT NULL,
                        FOREIGN KEY(`activityId`) REFERENCES `activity_log`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                """
                )
                database.execSQL("CREATE INDEX IF NOT EXISTS `index_card_history_activityId` ON `card_history` (`activityId`)")
            }
        }


        fun getDatabase(context: Context): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                val instance = Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "app_database"
                )
                    .addMigrations(
                        MIGRATION_17_18,
                        MIGRATION_18_19
                    ) // Add other migrations here if they exist
                    .fallbackToDestructiveMigration()
                    .build()
                INSTANCE = instance
                instance
            }
        }
    }
}