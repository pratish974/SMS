package com.dns.sms.ui

import android.content.Context
import androidx.core.content.edit
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/** Small UI flags. No message data lives here. */
@Singleton
class AppPrefs @Inject constructor(@ApplicationContext ctx: Context) {
    private val sp = ctx.getSharedPreferences("app", Context.MODE_PRIVATE)

    private val acceptedState = MutableStateFlow(sp.getBoolean(KEY_ACCEPTED, false))
    val disclosureAccepted: StateFlow<Boolean> = acceptedState.asStateFlow()

    fun setDisclosureAccepted(value: Boolean) {
        sp.edit { putBoolean(KEY_ACCEPTED, value) }
        acceptedState.value = value
    }

    var wasDefaultOnce: Boolean
        get() = sp.getBoolean(KEY_WAS_DEFAULT, false)
        set(v) = sp.edit { putBoolean(KEY_WAS_DEFAULT, v) }

    var askedRuntimePermissions: Boolean
        get() = sp.getBoolean(KEY_ASKED_PERMS, false)
        set(v) = sp.edit { putBoolean(KEY_ASKED_PERMS, v) }

    /** The Messages folder open when the app was last used (an enum name), for "Last opened". */
    var lastFolder: String?
        get() = sp.getString(KEY_LAST_FOLDER, null)
        set(v) = sp.edit { putString(KEY_LAST_FOLDER, v) }

    /** The Reminders tab asked once for "Alarms & reminders" (closing the dialog counts). */
    var askedAlarmAccess: Boolean
        get() = sp.getBoolean(KEY_ASKED_ALARMS, false)
        set(v) = sp.edit { putBoolean(KEY_ASKED_ALARMS, v) }

    /** The first-run introduction was finished (it is shown once, before the disclosure). */
    var introSeen: Boolean
        get() = sp.getBoolean(KEY_INTRO_SEEN, false)
        set(v) = sp.edit { putBoolean(KEY_INTRO_SEEN, v) }

    /** "Organizing your messages" was shown (or wasn't needed): never again after the first time. */
    var organizingShown: Boolean
        get() = sp.getBoolean(KEY_ORGANIZING_SHOWN, false)
        set(v) = sp.edit { putBoolean(KEY_ORGANIZING_SHOWN, v) }

    private companion object {
        const val KEY_INTRO_SEEN = "intro_seen"
        const val KEY_ORGANIZING_SHOWN = "organizing_shown"
        const val KEY_ASKED_ALARMS = "asked_alarm_access"
        const val KEY_LAST_FOLDER = "last_folder"
        const val KEY_ACCEPTED = "disclosure_accepted"
        const val KEY_WAS_DEFAULT = "was_default_once"
        const val KEY_ASKED_PERMS = "asked_runtime_permissions"
    }
}
