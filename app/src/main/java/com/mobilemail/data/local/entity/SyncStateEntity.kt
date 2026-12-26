package com.mobilemail.data.local.entity

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "sync_state")
data class SyncStateEntity(
    @PrimaryKey
    val localAccountId: String,
    val mailboxState: String? = null,
    val emailState: String? = null,
    val updatedAt: Long = System.currentTimeMillis()
)
