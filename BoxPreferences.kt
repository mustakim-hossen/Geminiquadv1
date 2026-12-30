package com.mustakim.geminiquad

import android.content.Context
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.map

private val Context.store by preferencesDataStore("boxes")

enum class UaMode { CLEAN, DESKTOP, SYSTEM }
data class Box(val id: Int, val label: String, val ua: UaMode, val account: Int?) {
    val profile get() = "gemini_${id + 1}"
    val homeUrl get() = if (account == null) "https://gemini.google.com/app"
        else "https://gemini.google.com/u/$account/app"
}
/** order[0] is the main box; order[1..3] are the side boxes, top to bottom. */
data class Settings(val boxes: List<Box>, val order: List<Int>, val lowRam: Boolean)

class BoxPreferences(private val context: Context) {
    private val names = listOf("Personal", "Work", "Study", "Extra")
    private val orderKey = stringPreferencesKey("order")
    private val lowRamKey = booleanPreferencesKey("lowRam")
    private fun label(i: Int) = stringPreferencesKey("label$i")
    private fun ua(i: Int) = stringPreferencesKey("ua$i")
    private fun account(i: Int) = intPreferencesKey("account$i")

    val settings = context.store.data.map { p ->
        val order = p[orderKey]?.split(",")?.mapNotNull { it.toIntOrNull() }
            ?.takeIf { it.sorted() == listOf(0, 1, 2, 3) } ?: listOf(0, 1, 2, 3)
        Settings(
            List(4) { i ->
                Box(i, p[label(i)] ?: names[i],
                    UaMode.entries.firstOrNull { it.name == p[ua(i)] } ?: UaMode.CLEAN, p[account(i)])
            },
            order, p[lowRamKey] ?: false
        )
    }
    suspend fun setOrder(order: List<Int>) { context.store.edit { it[orderKey] = order.joinToString(",") } }
    suspend fun setLabel(i: Int, v: String) { context.store.edit { it[label(i)] = v.trim().take(20) } }
    suspend fun setUa(i: Int, v: UaMode) { context.store.edit { it[ua(i)] = v.name } }
    suspend fun setAccount(i: Int, v: Int?) {
        context.store.edit { if (v == null) it.remove(account(i)) else it[account(i)] = v }
    }
    suspend fun setLowRam(v: Boolean) { context.store.edit { it[lowRamKey] = v } }
}
