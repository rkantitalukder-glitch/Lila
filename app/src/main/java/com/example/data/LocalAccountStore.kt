package com.example.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.model.Country2Fa
import com.example.model.SavedAccountRecord
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject

private val Context.autoTaskDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "autotask_prefs"
)

class LocalAccountStore(private val context: Context) {

    private object Keys {
        val ACCOUNT_PASSWORD = stringPreferencesKey("account_password")
        val SELECTED_COUNTRY = stringPreferencesKey("selected_country")
        val SAVED_ACCOUNTS_JSON = stringPreferencesKey("saved_accounts_json")
        val TELEGRAM_JOINED_URL = stringPreferencesKey("telegram_joined_url")
    }

    val accountPassword: Flow<String> = context.autoTaskDataStore.data.map { prefs ->
        prefs[Keys.ACCOUNT_PASSWORD] ?: ""
    }

    val selectedCountry: Flow<Country2Fa> = context.autoTaskDataStore.data.map { prefs ->
        Country2Fa.fromCode(prefs[Keys.SELECTED_COUNTRY])
    }

    val joinedTelegramUrl: Flow<String> = context.autoTaskDataStore.data.map { prefs ->
        prefs[Keys.TELEGRAM_JOINED_URL] ?: ""
    }

    val savedAccounts: Flow<List<SavedAccountRecord>> = context.autoTaskDataStore.data.map { prefs ->
        parseAccountsJson(prefs[Keys.SAVED_ACCOUNTS_JSON] ?: "[]")
    }

    suspend fun savePassword(password: String) {
        context.autoTaskDataStore.edit { prefs ->
            prefs[Keys.ACCOUNT_PASSWORD] = password
        }
    }

    suspend fun saveCountry(country: Country2Fa) {
        context.autoTaskDataStore.edit { prefs ->
            prefs[Keys.SELECTED_COUNTRY] = country.code
        }
    }

    suspend fun markTelegramJoined(normalizedUrl: String) {
        context.autoTaskDataStore.edit { prefs ->
            prefs[Keys.TELEGRAM_JOINED_URL] = normalizedUrl.trim()
        }
    }

    suspend fun upsertSavedAccount(record: SavedAccountRecord) {
        context.autoTaskDataStore.edit { prefs ->
            val current = parseAccountsJson(prefs[Keys.SAVED_ACCOUNTS_JSON] ?: "[]").toMutableList()
            val idx = current.indexOfFirst {
                (record.phone.isNotBlank() && it.phone == record.phone) ||
                    (record.email.isNotBlank() && it.email == record.email)
            }
            if (idx >= 0) {
                current[idx] = record
            } else {
                current.add(0, record)
            }
            prefs[Keys.SAVED_ACCOUNTS_JSON] = encodeAccountsJson(current)
        }
    }

    suspend fun clearSavedAccounts() {
        context.autoTaskDataStore.edit { prefs ->
            prefs[Keys.SAVED_ACCOUNTS_JSON] = "[]"
        }
    }

    private fun parseAccountsJson(raw: String): List<SavedAccountRecord> {
        return try {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    add(
                        SavedAccountRecord(
                            phone = obj.optString("phone"),
                            password = obj.optString("password"),
                            username = obj.optString("username"),
                            email = obj.optString("email"),
                            country = obj.optString("country", "BD"),
                            dob = obj.optString("dob", "06/15/1999"),
                            twoFactorKey = obj.optString("twoFactorKey", ""),
                            createdAtIso = obj.optString("createdAtIso")
                        )
                    )
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun encodeAccountsJson(list: List<SavedAccountRecord>): String {
        val arr = JSONArray()
        for (item in list) {
            arr.put(
                JSONObject().apply {
                    put("phone", item.phone)
                    put("password", item.password)
                    put("username", item.username)
                    put("email", item.email)
                    put("country", item.country)
                    put("dob", item.dob)
                    put("twoFactorKey", item.twoFactorKey)
                    put("createdAtIso", item.createdAtIso)
                }
            )
        }
        return arr.toString()
    }
}
