package com.example.easyvoice.data.model

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import com.example.easyvoice.data.model.Activity

@Entity(
    tableName = "card_history",
    foreignKeys = [ForeignKey(
        entity = Activity::class,
        parentColumns = ["id"],
        childColumns = ["activityId"],
        onDelete = ForeignKey.CASCADE
    )],
    indices = [Index(value = ["activityId"])]
)
data class CardHistory(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val activityId: Long,
    val cardTrelloId: String?,
    val preChangeStateJson: String // JSON string of the Card object before the change
)