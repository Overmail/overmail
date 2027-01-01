package es.jvbabi.overmail.data.database.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import es.jvbabi.overmail.data.database.entity.DbOvermailAccount
import kotlinx.coroutines.flow.Flow
import kotlin.uuid.Uuid

@Dao
interface OvermailAccountDao {
    @Query("SELECT * FROM overmail_account")
    fun all(): Flow<List<DbOvermailAccount>>

    @Upsert
    suspend fun insert(account: DbOvermailAccount)

    @Query("SELECT * FROM overmail_account WHERE id = :id")
    fun findById(id: Uuid): Flow<DbOvermailAccount?>

    /**
     * Removes the account signed in with [token], and with it everything cached for it. By token
     * rather than by id: an account that has signed in again meanwhile has another one and stays.
     */
    @Query("DELETE FROM overmail_account WHERE token = :token")
    suspend fun deleteByToken(token: String): Int
}