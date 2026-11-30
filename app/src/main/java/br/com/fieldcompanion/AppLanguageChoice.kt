package br.com.fieldcompanion

import android.app.LocaleManager
import android.content.Context
import android.os.Build
import android.os.LocaleList
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat

internal enum class AppLanguageChoice(val languageTags: String, val label: Int) {
    SYSTEM_DEFAULT("", R.string.language_system_default),
    ENGLISH("en", R.string.language_english),
    PORTUGUESE_BRAZIL("pt-BR", R.string.language_portuguese_brazil);

    fun toLocaleListCompat(): LocaleListCompat = LocaleListCompat.forLanguageTags(languageTags)

    companion object {
        fun fromLanguageTags(languageTags: String): AppLanguageChoice = when {
            languageTags.isBlank() -> SYSTEM_DEFAULT
            languageTags.split(',').first().trim().equals("pt-BR", ignoreCase = true) -> PORTUGUESE_BRAZIL
            languageTags.split(',').first().trim().startsWith("en", ignoreCase = true) -> ENGLISH
            else -> SYSTEM_DEFAULT
        }
    }
}

internal fun currentAppLanguage(context: Context): AppLanguageChoice {
    val tags = if (Build.VERSION.SDK_INT >= 33) {
        context.getSystemService(LocaleManager::class.java).applicationLocales.toLanguageTags()
    } else {
        AppCompatDelegate.getApplicationLocales().toLanguageTags()
    }
    return AppLanguageChoice.fromLanguageTags(tags)
}

internal fun setAppLanguage(context: Context, choice: AppLanguageChoice) {
    if (Build.VERSION.SDK_INT >= 33) {
        context.getSystemService(LocaleManager::class.java).applicationLocales =
            LocaleList.forLanguageTags(choice.languageTags)
    } else {
        AppCompatDelegate.setApplicationLocales(choice.toLocaleListCompat())
    }
}
