package com.example.easyvoice.data.model

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "checklist_items",
    foreignKeys = [ForeignKey(
        entity = Checklist::class,
        parentColumns = ["id"],
        childColumns = ["checklistId"],
        onDelete = ForeignKey.CASCADE
    )],
    indices = [Index(value = ["checklistId"]), Index(value = ["trelloId"], unique = true)]
)
data class ChecklistItem(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val checklistId: Long,
    var trelloId: String?,
    var name: String,
    var state: String = "incomplete", // "incomplete" or "complete"
    var isSynced: Boolean = false,
    var pendingDelete: Boolean = false
)