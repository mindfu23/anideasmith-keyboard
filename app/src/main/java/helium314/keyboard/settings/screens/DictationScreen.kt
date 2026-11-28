// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.settings.screens

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.speech.RecognitionService
import android.speech.SpeechRecognizer
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.core.content.edit
import helium314.keyboard.latin.R
import helium314.keyboard.latin.permissions.PermissionsUtil
import helium314.keyboard.latin.settings.DebugSettings
import helium314.keyboard.latin.settings.Defaults
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.Log
import helium314.keyboard.latin.utils.Theme
import helium314.keyboard.latin.utils.getActivity
import helium314.keyboard.latin.utils.prefs
import helium314.keyboard.latin.utils.previewDark
import helium314.keyboard.settings.SearchSettingsScreen
import helium314.keyboard.settings.Setting
import helium314.keyboard.settings.SettingsActivity
import helium314.keyboard.settings.SettingsWithoutKey
import helium314.keyboard.settings.initPreview
import androidx.compose.material3.Text
import helium314.keyboard.latin.voice.UnavailableEngines
import helium314.keyboard.latin.voice.RecognitionMode
import helium314.keyboard.latin.voice.VoiceSessionPolicy.ShortFormKeyGroup
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import helium314.keyboard.settings.dialogs.InfoDialog
import helium314.keyboard.settings.dialogs.MultiListPickerDialog
import helium314.keyboard.settings.preferences.ListPreference
import helium314.keyboard.settings.preferences.Preference
import helium314.keyboard.settings.preferences.SwitchPreference

/**
 * Everything about dictation in one place. Until 2026-09-29 these lived at the end of Preferences,
 * with the dictated-text log switch in About beside Save log; Save log is repeated here so that
 * switch still sits next to it.
 */
@Composable
fun DictationScreen(
    onClickBack: () -> Unit,
) {
    val prefs = LocalContext.current.prefs()
    val b = (LocalContext.current.getActivity() as? SettingsActivity)?.prefChanged?.collectAsState()
    if ((b?.value ?: 0) < 0)
        Log.v("irrelevant", "stupid way to trigger recomposition on preference change")
    // the rest only mean anything once dictation keeps the keyboard up
    val inlineVoiceInput = prefs.getBoolean(Settings.PREF_USE_INLINE_VOICE_INPUT, Defaults.PREF_USE_INLINE_VOICE_INPUT)
    val items = listOf(
        Settings.PREF_USE_INLINE_VOICE_INPUT,
        if (inlineVoiceInput) R.string.settings_category_voice_punctuation else null,
        if (inlineVoiceInput) Settings.PREF_VOICE_INPUT_AUTO_PUNCTUATION else null,
        if (inlineVoiceInput) Settings.PREF_VOICE_INPUT_SPOKEN_PUNCTUATION else null,
        if (inlineVoiceInput) Settings.PREF_VOICE_INPUT_SENTENCE_CAPS else null,
        if (inlineVoiceInput) R.string.settings_category_voice_short_form else null,
        if (inlineVoiceInput) Settings.PREF_VOICE_INPUT_SHORT_FORM_KEEP_ON_TAB else null,
        if (inlineVoiceInput) Settings.PREF_VOICE_INPUT_SHORT_FORM_IGNORED_KEYS else null,
        if (inlineVoiceInput) R.string.voice_long_form else null,
        if (inlineVoiceInput) Settings.PREF_VOICE_INPUT_KEEP_TYPING else null,
        if (inlineVoiceInput) Settings.PREF_VOICE_INPUT_LONG_FORM_BEEPS else null,
        if (inlineVoiceInput) R.string.settings_category_voice_recognition else null,
        if (inlineVoiceInput && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
            Settings.PREF_VOICE_INPUT_RECOGNITION else null,
        if (inlineVoiceInput) Settings.PREF_VOICE_INPUT_SERVICE else null,
        R.string.settings_category_voice_troubleshooting,
        DebugSettings.PREF_LOG_DICTATED_TEXT,
        SettingsWithoutKey.SAVE_LOG,
    )
    SearchSettingsScreen(
        onClickBack = onClickBack,
        title = stringResource(R.string.settings_screen_dictation),
        settings = items
    )
}

fun createDictationSettings(context: Context) = listOf(
    Setting(context, Settings.PREF_VOICE_INPUT_LONG_FORM_BEEPS,
        R.string.voice_input_long_form_beeps, R.string.voice_input_long_form_beeps_summary
    ) { SwitchPreference(it, Defaults.PREF_VOICE_INPUT_LONG_FORM_BEEPS) },
    Setting(context, Settings.PREF_VOICE_INPUT_SHORT_FORM_KEEP_ON_TAB,
        R.string.voice_input_short_form_keep_on_tab, R.string.voice_input_short_form_keep_on_tab_summary
    ) { SwitchPreference(it, Defaults.PREF_VOICE_INPUT_SHORT_FORM_KEEP_ON_TAB) },
    Setting(context, Settings.PREF_VOICE_INPUT_SHORT_FORM_IGNORED_KEYS,
        R.string.voice_input_short_form_ignored_keys
    ) { setting ->
        val prefs = LocalContext.current.prefs()
        var showDialog by remember { mutableStateOf(false) }
        val selected = ShortFormKeyGroup.parse(
            prefs.getString(setting.key, Defaults.PREF_VOICE_INPUT_SHORT_FORM_IGNORED_KEYS))
        Preference(
            name = setting.title,
            description = if (selected.isEmpty()) stringResource(R.string.voice_input_short_form_ignored_keys_none)
                else selected.sortedBy { it.ordinal }.map { stringResource(it.labelRes()) }.joinToString(", "),
            onClick = { showDialog = true }
        )
        if (showDialog) {
            MultiListPickerDialog(
                onDismissRequest = { showDialog = false },
                items = ShortFormKeyGroup.entries,
                onConfirmed = { prefs.edit { putString(setting.key, ShortFormKeyGroup.serialize(it)) } },
                title = { Text(setting.title) },
                initialSelection = selected.toList(),
                getItemName = { stringResource(it.labelRes()) },
            )
        }
    },
    Setting(context, Settings.PREF_USE_INLINE_VOICE_INPUT,
        R.string.use_inline_voice_input, R.string.use_inline_voice_input_summary
    ) { setting ->
        // mirrors the READ_CONTACTS switch in TextCorrectionScreen: the permission is only ever
        // requested from here, because an InputMethodService cannot show a permission dialog
        val activity = LocalContext.current.getActivity() ?: return@Setting
        var granted by remember {
            mutableStateOf(PermissionsUtil.checkAllPermissionsGranted(activity, Manifest.permission.RECORD_AUDIO))
        }
        val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
            granted = it
            if (granted)
                activity.prefs().edit { putBoolean(setting.key, true) }
            else
                Toast.makeText(activity, R.string.voice_input_no_permission, Toast.LENGTH_LONG).show()
        }
        SwitchPreference(setting, Defaults.PREF_USE_INLINE_VOICE_INPUT,
            allowCheckedChange = {
                if (!it) true
                else if (!SpeechRecognizer.isRecognitionAvailable(activity)) {
                    Toast.makeText(activity, R.string.voice_input_not_available, Toast.LENGTH_LONG).show()
                    false
                } else if (!granted) {
                    launcher.launch(Manifest.permission.RECORD_AUDIO)
                    false
                } else true
            }
        )
    },
    Setting(context, Settings.PREF_VOICE_INPUT_KEEP_TYPING,
        R.string.voice_input_keep_typing, R.string.voice_input_keep_typing_summary
    ) {
        SwitchPreference(it, Defaults.PREF_VOICE_INPUT_KEEP_TYPING)
    },
    // The two are opposite answers to the same question, so turning one on turns the other off.
    // Both off is a third answer -- no punctuation from anywhere -- and stays reachable.
    Setting(context, Settings.PREF_VOICE_INPUT_AUTO_PUNCTUATION,
        R.string.voice_input_auto_punctuation, R.string.voice_input_auto_punctuation_summary
    ) { setting ->
        val ctx = LocalContext.current
        // The engine only formats when on-device recognition is asked for (Google rejects
        // EXTRA_ENABLE_FORMATTING otherwise), so this switch would do nothing without it.
        SwitchPreference(setting, Defaults.PREF_VOICE_INPUT_AUTO_PUNCTUATION) { on ->
            if (on) ctx.prefs().edit {
                putBoolean(Settings.PREF_VOICE_INPUT_SPOKEN_PUNCTUATION, false)
                // Auto never asks for on-device, so it cannot punctuate; the other two can
                if (recognitionMode(ctx) == RecognitionMode.AUTO)
                    putString(Settings.PREF_VOICE_INPUT_RECOGNITION, RecognitionMode.PREFER_ON_DEVICE.prefValue)
            }
        }
    },
    Setting(context, Settings.PREF_VOICE_INPUT_SPOKEN_PUNCTUATION,
        R.string.voice_input_spoken_punctuation, R.string.voice_input_spoken_punctuation_summary
    ) { setting ->
        val ctx = LocalContext.current
        var showOptions by remember { mutableStateOf(false) }
        // the command list is long, so it lives in a pop-up behind an "Options" link (user's call,
        // 2026-11-28) rather than in the description
        Column {
            SwitchPreference(setting, Defaults.PREF_VOICE_INPUT_SPOKEN_PUNCTUATION) { on ->
                if (on) ctx.prefs().edit { putBoolean(Settings.PREF_VOICE_INPUT_AUTO_PUNCTUATION, false) }
            }
            Text(
                text = stringResource(R.string.voice_input_spoken_punctuation_options_link),
                color = MaterialTheme.colorScheme.primary,
                style = MaterialTheme.typography.bodyMedium,
                textDecoration = TextDecoration.Underline,
                modifier = Modifier
                    .clickable { showOptions = true }
                    .padding(start = 12.dp, end = 12.dp, bottom = 10.dp)
            )
        }
        if (showOptions)
            InfoDialog(stringResource(R.string.voice_input_spoken_punctuation_options)) { showOptions = false }
    },
    Setting(context, Settings.PREF_VOICE_INPUT_SENTENCE_CAPS,
        R.string.voice_input_sentence_caps, R.string.voice_input_sentence_caps_summary
    ) { SwitchPreference(it, Defaults.PREF_VOICE_INPUT_SENTENCE_CAPS) },
    Setting(context, Settings.PREF_VOICE_INPUT_RECOGNITION,
        R.string.voice_input_prefer_offline, R.string.voice_input_prefer_offline_summary
    ) { setting ->
        val ctx = LocalContext.current
        val items = RecognitionMode.entries.map { stringResource(it.labelRes()) to it.prefValue }
        val notes = RecognitionMode.entries.associate { it.prefValue to stringResource(it.noteRes()) }
        ListPreference(setting, items, Defaults.PREF_VOICE_INPUT_RECOGNITION,
            getItemNote = { notes[it.second] },
            description = stringResource(R.string.voice_input_prefer_offline_summary)
        ) { value ->
            // the other half of the link above: Auto would leave automatic punctuation on but inert
            if (RecognitionMode.parse(value) == RecognitionMode.AUTO)
                ctx.prefs().edit { putBoolean(Settings.PREF_VOICE_INPUT_AUTO_PUNCTUATION, false) }
        }
    },
    Setting(context, Settings.PREF_VOICE_INPUT_SERVICE, R.string.voice_input_service) { setting ->
        // Also addresses upstream #1547, which asks to choose the engine. An empty value means
        // "whatever the system default is", so a user who never touches this is unaffected.
        val ctx = LocalContext.current
        val services = remember {
            val pm = ctx.packageManager
            listOf(ctx.getString(R.string.voice_input_service_default) to "") +
                pm.queryIntentServices(Intent(RecognitionService.SERVICE_INTERFACE), 0).map { info ->
                    val label = info.serviceInfo.applicationInfo.loadLabel(pm).toString()
                    label to ComponentName(info.serviceInfo.packageName, info.serviceInfo.name).flattenToString()
                }
        }
        // On-device only never uses a chosen engine, so the list is shown but has nothing to decide
        if (!recognitionMode(ctx).usesChosenEngine) {
            Preference(
                name = setting.title,
                description = stringResource(R.string.voice_input_service_not_used),
                onClick = { },
                modifier = Modifier.alpha(0.38f)
            )
            return@Setting
        }
        val unavailableNote = stringResource(R.string.voice_input_service_unavailable)
        ListPreference(setting, services, Defaults.PREF_VOICE_INPUT_SERVICE,
            isItemEnabled = { !UnavailableEngines.isUnavailable(it.second) },
            getItemNote = { if (UnavailableEngines.isUnavailable(it.second)) unavailableNote else null }
        )
    },
    Setting(context, DebugSettings.PREF_LOG_DICTATED_TEXT,
        R.string.log_dictated_text, R.string.log_dictated_text_summary
    ) {
        SwitchPreference(it, Defaults.PREF_LOG_DICTATED_TEXT)
    },
)

@Preview
@Composable
private fun Preview() {
    initPreview(LocalContext.current)
    Theme(previewDark) {
        Surface {
            DictationScreen { }
        }
    }
}

private fun recognitionMode(context: Context) = RecognitionMode.parse(
    context.prefs().getString(Settings.PREF_VOICE_INPUT_RECOGNITION, Defaults.PREF_VOICE_INPUT_RECOGNITION))

private fun RecognitionMode.labelRes() = when (this) {
    RecognitionMode.ON_DEVICE_ONLY -> R.string.voice_input_recognition_on_device_only
    RecognitionMode.PREFER_ON_DEVICE -> R.string.voice_input_recognition_prefer_on_device
    RecognitionMode.AUTO -> R.string.voice_input_recognition_auto
}

private fun RecognitionMode.noteRes() = when (this) {
    RecognitionMode.ON_DEVICE_ONLY -> R.string.voice_input_recognition_on_device_only_note
    RecognitionMode.PREFER_ON_DEVICE -> R.string.voice_input_recognition_prefer_on_device_note
    RecognitionMode.AUTO -> R.string.voice_input_recognition_auto_note
}

private fun ShortFormKeyGroup.labelRes() = when (this) {
    ShortFormKeyGroup.SHIFT -> R.string.voice_input_key_group_shift
    ShortFormKeyGroup.LAYOUT_SWITCH -> R.string.voice_input_key_group_layout_switch
    ShortFormKeyGroup.SPACE -> R.string.voice_input_key_group_space
    ShortFormKeyGroup.ENTER -> R.string.voice_input_key_group_enter
    ShortFormKeyGroup.DELETE -> R.string.voice_input_key_group_delete
    ShortFormKeyGroup.CURSOR -> R.string.voice_input_key_group_cursor
    ShortFormKeyGroup.UNDO_REDO -> R.string.voice_input_key_group_undo_redo
    ShortFormKeyGroup.PUNCTUATION -> R.string.voice_input_key_group_punctuation
}
