package com.example.easyvoice.data.model

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import com.example.easyvoice.data.model.Card

@Entity(
    tableName = "checklists",
    foreignKeys = [ForeignKey(
        entity = Card::class,
        parentColumns = ["id"],
        childColumns = ["cardId"],
        onDelete = ForeignKey.CASCADE
    )],
    indices = [Index(value = ["cardId"]), Index(value = ["trelloId"], unique = true)]
)
data class Checklist(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val cardId: Long,
    var trelloId: String?,
    var name: String,
    var isSynced: Boolean = false,
    var pendingDelete: Boolean = false
)