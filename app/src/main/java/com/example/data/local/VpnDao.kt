package com.example.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface VpnDao {
    @Query("SELECT * FROM vpn_configs ORDER BY isFavorite DESC, CASE WHEN latencyMs IS NULL THEN 1 ELSE 0 END, latencyMs ASC, addedAt DESC")
    fun observeAllConfigs(): Flow<List<VpnConfigEntity>>

    @Query("SELECT * FROM vpn_configs WHERE id = :id")
    suspend fun getConfigById(id: Long): VpnConfigEntity?

    @Query("SELECT * FROM vpn_configs")
    suspend fun getAllConfigsOnce(): List<VpnConfigEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertConfig(config: VpnConfigEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertConfigs(configs: List<VpnConfigEntity>)

    @Query("UPDATE vpn_configs SET latencyMs = :latencyMs WHERE id = :id")
    suspend fun updateLatency(id: Long, latencyMs: Int?)

    @Query("UPDATE vpn_configs SET isFavorite = :isFavorite WHERE id = :id")
    suspend fun updateFavorite(id: Long, isFavorite: Boolean)

    @Query("DELETE FROM vpn_configs WHERE id = :id")
    suspend fun deleteConfigById(id: Long)

    @Query("DELETE FROM vpn_configs WHERE sourceName = :sourceName")
    suspend fun deleteConfigsBySource(sourceName: String)

    // Subscription Sources
    @Query("SELECT * FROM subscription_sources ORDER BY id ASC")
    fun observeSources(): Flow<List<SubscriptionSourceEntity>>

    @Query("SELECT * FROM subscription_sources")
    suspend fun getSourcesOnce(): List<SubscriptionSourceEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSource(source: SubscriptionSourceEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSources(sources: List<SubscriptionSourceEntity>)

    @Update
    suspend fun updateSource(source: SubscriptionSourceEntity)

    @Query("DELETE FROM subscription_sources WHERE id = :id")
    suspend fun deleteSourceById(id: Long)

    // Telegram Proxies (kept separate from VPN configs)
    @Query("SELECT * FROM telegram_proxies ORDER BY CASE WHEN latencyMs IS NULL THEN 1 ELSE 0 END, latencyMs ASC, addedAt DESC")
    fun observeAllProxies(): Flow<List<TelegramProxyEntity>>

    @Query("SELECT * FROM telegram_proxies")
    suspend fun getAllProxiesOnce(): List<TelegramProxyEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertProxies(proxies: List<TelegramProxyEntity>)

    @Query("UPDATE telegram_proxies SET latencyMs = :latencyMs WHERE id = :id")
    suspend fun updateProxyLatency(id: Long, latencyMs: Int?)

    @Query("DELETE FROM telegram_proxies WHERE id = :id")
    suspend fun deleteProxyById(id: Long)

    @Query("DELETE FROM telegram_proxies WHERE sourceName = :sourceName")
    suspend fun deleteProxiesBySource(sourceName: String)

    // Telegram Proxy Channel Sources
    @Query("SELECT * FROM proxy_sources ORDER BY id ASC")
    fun observeProxySources(): Flow<List<ProxySourceEntity>>

    @Query("SELECT * FROM proxy_sources")
    suspend fun getProxySourcesOnce(): List<ProxySourceEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertProxySource(source: ProxySourceEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertProxySources(sources: List<ProxySourceEntity>)

    @Update
    suspend fun updateProxySource(source: ProxySourceEntity)

    @Query("DELETE FROM proxy_sources WHERE id = :id")
    suspend fun deleteProxySourceById(id: Long)
}
