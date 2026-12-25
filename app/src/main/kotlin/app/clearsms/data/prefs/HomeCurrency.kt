package app.clearsms.data.prefs

import app.clearsms.domain.parser.CurrencyContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/**
 * The currency a value with no currency of its own is in: the Settings
 * override, else the SIM / locale currency ([DeviceCurrency]). The SAME
 * fallback the SMS parser uses ([CurrencyContext.fallback]), so cash typed by
 * hand and an amount read from an SMS without a currency always agree.
 */
fun interface HomeCurrency {
    fun observe(): Flow<String>

    companion object {
        fun of(
            settings: SettingsRepository,
            deviceCurrency: String,
        ): HomeCurrency =
            HomeCurrency {
                settings.financeCurrency.map { override ->
                    CurrencyContext(deviceCurrency = deviceCurrency, override = override).fallback
                }
            }
    }
}
