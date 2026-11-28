/*
 * Copyright (C) 2008 The Android Open Source Project
 * modified
 * SPDX-License-Identifier: Apache-2.0 AND GPL-3.0-only
 */

package helium314.keyboard.latin;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.graphics.Color;
import android.inputmethodservice.InputMethodService;
import android.media.AudioManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Debug;
import android.os.Message;
import android.os.Process;
import android.os.SystemClock;
import android.util.Pair;
import android.speech.SpeechRecognizer;
import android.util.PrintWriterPrinter;
import android.util.Printer;
import android.view.KeyEvent;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.CompletionInfo;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InlineSuggestion;
import android.view.inputmethod.InlineSuggestionsRequest;
import android.view.inputmethod.InlineSuggestionsResponse;
import android.view.inputmethod.InputMethodSubtype;
import android.widget.Toast;

import helium314.keyboard.accessibility.AccessibilityUtils;
import helium314.keyboard.compat.ConfigurationCompatKt;
import helium314.keyboard.compat.EditorInfoCompatUtils;
import helium314.keyboard.compat.ImeCompat;
import helium314.keyboard.event.HapticEvent;
import helium314.keyboard.keyboard.KeyboardActionListener;
import helium314.keyboard.keyboard.KeyboardActionListenerImpl;
import helium314.keyboard.keyboard.KeyboardMode;
import helium314.keyboard.keyboard.emoji.EmojiPalettesView;
import helium314.keyboard.keyboard.emoji.EmojiSearchActivity;
import helium314.keyboard.keyboard.internal.KeyboardIconsSet;
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode;
import helium314.keyboard.latin.common.InsetsOutlineProvider;
import helium314.keyboard.dictionarypack.DictionaryPackConstants;
import helium314.keyboard.event.Event;
import helium314.keyboard.event.InputTransaction;
import helium314.keyboard.keyboard.Keyboard;
import helium314.keyboard.keyboard.KeyboardId;
import helium314.keyboard.keyboard.KeyboardLayoutSet;
import helium314.keyboard.keyboard.KeyboardSwitcher;
import helium314.keyboard.keyboard.MainKeyboardView;
import helium314.keyboard.latin.SuggestedWords.SuggestedWordInfo;
import helium314.keyboard.latin.common.ColorType;
import helium314.keyboard.latin.common.Constants;
import helium314.keyboard.latin.common.CoordinateUtils;
import helium314.keyboard.latin.common.InputPointers;
import helium314.keyboard.latin.common.ViewOutlineProviderUtilsKt;
import helium314.keyboard.latin.define.DebugFlags;
import helium314.keyboard.latin.inputlogic.InputLogic;
import helium314.keyboard.latin.personalization.PersonalizationHelper;
import helium314.keyboard.latin.permissions.PermissionsUtil;
import helium314.keyboard.latin.settings.DebugSettings;
import helium314.keyboard.latin.settings.Settings;
import helium314.keyboard.latin.settings.SettingsValues;
import helium314.keyboard.latin.suggestions.SuggestionStripView;
import helium314.keyboard.latin.suggestions.SuggestionStripViewAccessor;
import helium314.keyboard.latin.touchinputconsumer.GestureConsumer;
import helium314.keyboard.latin.voice.SpokenPunctuation;
import helium314.keyboard.latin.voice.VoiceInputController;
import helium314.keyboard.latin.voice.NotificationSoundMute;
import helium314.keyboard.latin.voice.VoiceInputStrip;
import helium314.keyboard.latin.voice.VoiceSessionPolicy;
import helium314.keyboard.latin.utils.ColorUtilKt;
import helium314.keyboard.latin.utils.FloatingKeyboardUtils;
import helium314.keyboard.latin.utils.FoldableUtils;
import helium314.keyboard.latin.utils.GestureDataGatheringKt;
import helium314.keyboard.latin.utils.GestureDataGatheringSettings;
import helium314.keyboard.latin.utils.InputTypeUtils;
import helium314.keyboard.latin.utils.InlineAutofillUtils;
import helium314.keyboard.latin.utils.InputMethodPickerKt;
import helium314.keyboard.latin.utils.JniUtils;
import helium314.keyboard.latin.utils.KtxKt;
import helium314.keyboard.latin.utils.LeakGuardHandlerWrapper;
import helium314.keyboard.latin.utils.Log;
import helium314.keyboard.latin.utils.BackgroundGatheringCache;
import helium314.keyboard.latin.utils.RecapitalizeMode;
import helium314.keyboard.latin.utils.StatsUtils;
import helium314.keyboard.latin.utils.StatsUtilsManager;
import helium314.keyboard.latin.utils.SubtypeLocaleUtils;
import helium314.keyboard.latin.utils.SubtypeSettings;
import helium314.keyboard.latin.utils.SubtypeState;
import helium314.keyboard.latin.utils.ToolbarMode;
import helium314.keyboard.settings.SettingsActivity2;
import kotlin.Unit;

import java.io.FileDescriptor;
import java.io.PrintWriter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.RequiresApi;
import androidx.core.content.ContextCompat;

/**
 * Input method implementation for Qwerty'ish keyboard.
 */
public class LatinIME extends InputMethodService implements
        SuggestionStripView.Listener, SuggestionStripViewAccessor,
        DictionaryFacilitator.DictionaryInitializationListener {
    static final String TAG = LatinIME.class.getSimpleName();
    private static final boolean TRACE = false;

    private static final int EXTENDED_TOUCHABLE_REGION_HEIGHT = 100;
    private static final int PERIOD_FOR_AUDIO_AND_HAPTIC_FEEDBACK_IN_KEY_REPEAT = 2;
    private static final int PENDING_IMS_CALLBACK_DURATION_MILLIS = 800;
    static final long DELAY_WAIT_FOR_DICTIONARY_LOAD_MILLIS = TimeUnit.SECONDS.toMillis(2);
    static final long DELAY_DEALLOCATE_MEMORY_MILLIS = TimeUnit.SECONDS.toMillis(10);

    /**
     * The name of the scheme used by the Package Manager to warn of a new package installation,
     * replacement or removal.
     */
    private static final String SCHEME_PACKAGE = "package";

    final Settings mSettings;
    public final KeyboardActionListener mKeyboardActionListener;
    private int mOriginalNavBarColor = 0;
    private int mOriginalNavBarFlags = 0;

    // UIHandler is needed when creating InputLogic
    public final UIHandler mHandler = new UIHandler(this);
    private DictionaryFacilitator mDictionaryFacilitator = // non-final for active gesture data gathering, revert when data gathering phase is done (end of 2026 latest)
            DictionaryFacilitatorProvider.getDictionaryFacilitator(false);
    private final DictionaryFacilitator mOriginalDictionaryFacilitator = mDictionaryFacilitator;
    final InputLogic mInputLogic = new InputLogic(this, this, mDictionaryFacilitator);
    // created on first use, so the recognizer is never bound unless the user enables the feature
    @Nullable private VoiceInputController mVoiceInputController;
    // whether the current dictation session produced any text at all
    private boolean mVoiceInputGotResults = false;
    // when we last wrote dictated text, so echoes of our own writes are not read as the user
    // moving the caret. SystemClock.uptimeMillis, not wall clock.
    private long mVoiceInputLastWrite = 0;
    private NotificationSoundMute mNotificationSoundMute;
    // what this dictation session has committed, so text the engine re-sends can be recognised as a
    // repeat rather than appended. Emptied between sessions, never persisted.
    @NonNull private final StringBuilder mVoiceStreamed = new StringBuilder();
    // dictated text that is on screen but no longer ours to correct, because the user typed behind
    // it. The engine repeats the whole utterance in every partial, so it has to stay in the
    // comparison; it is only the delete that must keep off it.
    @NonNull private final StringBuilder mVoiceFrozen = new StringBuilder();
    // whether what precedes the current utterance finishes a sentence, and so whether the utterance
    // may begin one. Read from the document once per utterance, while our own run is still empty.
    private boolean mVoiceAfterSentenceEnd = true;
    // whether the engine has already been reported as having rewritten text behind the freeze line.
    // The condition holds for every payload that follows, so reporting each one counts payloads
    // rather than freezes: five edits in one session read as forty-eight faults.
    private boolean mVoiceDivergenceLogged = false;
    /** Whether mVoiceStreamed came from a partial, so its last mark is the engine's provisional one. */
    private boolean mVoiceStreamedProvisional = false;
    /** Whether the frozen text ends where a provisional mark was taken off it. */
    private boolean mVoiceFrozenEndDropped = false;
    // whether the dictation state is currently being shown: the highlighted voice key and the
    // space bar label. Not a view — see showDictationUi for the row that used to live here.
    private boolean mVoiceInputUiShown = false;
    // A failed dictation says why on the space bar, with the voice key tinted, rather than in a
    // toast: Android drops toasts from a keyboard whose notifications are off, which made every
    // failure look like the key doing nothing. Cleared by the next key, or after this long.
    private static final long DICTATION_ERROR_MILLIS = 3000;
    private boolean mDictationErrorShown = false;
    private final Runnable mClearDictationError = this::clearDictationError;
    // the mic key stopped the session, so an empty session is what the user chose, not a failure
    private boolean mVoiceInputStoppedByUser = false;
    /**
     * Whether this session writes each finished utterance once, with nothing streamed and nothing
     * deleted. Switched on for the rest of a session when the field cannot be read back or no
     * longer ends with what dictation wrote -- see {@link #enterFinalsOnly}.
     */
    private boolean mVoiceFinalsOnly = false;
    /** The field the session is in, for telling a hidden keyboard's return from a move elsewhere. */
    @Nullable private VoiceSessionPolicy.FieldIdentity mVoiceField;
    /** Set while a long-form session waits for a hidden keyboard to come back. */
    private boolean mVoiceHidden = false;
    private long mVoiceHiddenAt = 0;
    /** Engine text that arrived while the keyboard was hidden, as (text, finalised), in order. */
    @NonNull private final ArrayList<Pair<String, Boolean>> mVoiceHeld = new ArrayList<>();
    private final Runnable mVoiceHiddenExpiry = this::onVoiceHiddenExpiry;
    /** Whether the current utterance began at the start of a line, so wants no leading space. */
    private boolean mVoiceAtLineStart = false;

    // TODO: Move these {@link View}s to {@link KeyboardSwitcher}.
    private View mInputView;
    private InsetsOutlineProvider mInsetsUpdater;
    private SuggestionStripView mSuggestionStripView;

    private RichInputMethodManager mRichImm;
    final KeyboardSwitcher mKeyboardSwitcher;
    private final SubtypeState mSubtypeState = new SubtypeState((InputMethodSubtype subtype) -> { switchToSubtype(subtype); return Unit.INSTANCE; });
    private final StatsUtilsManager mStatsUtilsManager;
    // Working variable for {@link #startShowingInputView()} and
    // {@link #onEvaluateInputViewShown()}.
    private boolean mIsExecutingStartShowingInputView;

    // Used for re-initialize keyboard layout after onConfigurationChange.
    @Nullable
    private Context mDisplayContext;

    // Object for reacting to adding/removing a dictionary pack.
    private final BroadcastReceiver mDictionaryPackInstallReceiver =
            new DictionaryPackInstallBroadcastReceiver(this);

    private final BroadcastReceiver mDictionaryDumpBroadcastReceiver =
            new DictionaryDumpBroadcastReceiver(this);

    FoldableUtils.FoldableObserver foldableObserver;

    final static class RestartAfterDeviceUnlockReceiver extends BroadcastReceiver {
        @Override
        public void onReceive(Context context, Intent intent) {
            final String action = intent.getAction();
            // Restart the keyboard if credential encrypted storage is unlocked. This reloads the
            // dictionary and other data from credential-encrypted storage (with the onCreate()
            // method).
            if (Intent.ACTION_USER_UNLOCKED.equals(action)) {
                final int myPid = Process.myPid();
                Log.i(TAG, "Killing my process: pid=" + myPid);
                Process.killProcess(myPid);
            } else {
                Log.e(TAG, "Unexpected intent " + intent);
            }
        }
    }
    final RestartAfterDeviceUnlockReceiver mRestartAfterDeviceUnlockReceiver = new RestartAfterDeviceUnlockReceiver();

    private AlertDialog mOptionsDialog;

    private final boolean mIsHardwareAcceleratedDrawingEnabled;

    private GestureConsumer mGestureConsumer = GestureConsumer.NULL_GESTURE_CONSUMER;

    private final ClipboardHistoryManager mClipboardHistoryManager = new ClipboardHistoryManager(this);

    public static final class UIHandler extends LeakGuardHandlerWrapper<LatinIME> {
        private static final int MSG_UPDATE_SHIFT_STATE = 0;
        private static final int MSG_PENDING_IMS_CALLBACK = 1;
        private static final int MSG_UPDATE_SUGGESTION_STRIP = 2;
        private static final int MSG_SHOW_GESTURE_PREVIEW_AND_SET_SUGGESTIONS = 3;
        private static final int MSG_RESUME_SUGGESTIONS = 4;
        private static final int MSG_REOPEN_DICTIONARIES = 5;
        private static final int MSG_UPDATE_TAIL_BATCH_INPUT_COMPLETED = 6;
        private static final int MSG_RESET_CACHES = 7;
        private static final int MSG_WAIT_FOR_DICTIONARY_LOAD = 8;
        private static final int MSG_DEALLOCATE_MEMORY = 9;
        private static final int MSG_SWITCH_LANGUAGE_AUTOMATICALLY = 10;
        // Update this when adding new messages
        private static final int MSG_LAST = MSG_SWITCH_LANGUAGE_AUTOMATICALLY;

        private static final int ARG1_NOT_GESTURE_INPUT = 0;
        private static final int ARG1_DISMISS_GESTURE_FLOATING_PREVIEW_TEXT = 1;
        private static final int ARG1_SHOW_GESTURE_FLOATING_PREVIEW_TEXT = 2;
        private static final int ARG2_UNUSED = 0;
        private static final int ARG1_TRUE = 1;

        private int mDelayInMillisecondsToUpdateSuggestions;
        private int mDelayInMillisecondsToUpdateShiftState;

        public UIHandler(@NonNull final LatinIME ownerInstance) {
            super(ownerInstance);
        }

        public void onCreate() {
            final LatinIME latinIme = getOwnerInstance();
            if (latinIme == null) {
                return;
            }
            final Resources res = latinIme.getResources();
            mDelayInMillisecondsToUpdateSuggestions = res.getInteger(
                    R.integer.config_delay_in_milliseconds_to_update_suggestions);
            mDelayInMillisecondsToUpdateShiftState = res.getInteger(
                    R.integer.config_delay_in_milliseconds_to_update_shift_state);
        }

        @Override
        public void handleMessage(@NonNull final Message msg) {
            final LatinIME latinIme = getOwnerInstance();
            if (latinIme == null) {
                return;
            }
            switch (msg.what) {
                case MSG_UPDATE_SUGGESTION_STRIP:
                    cancelUpdateSuggestionStrip();
                    latinIme.mInputLogic.performUpdateSuggestionStripSync(
                            latinIme.mSettings.getCurrent(), msg.arg1 /* inputStyle */);
                    break;
                case MSG_UPDATE_SHIFT_STATE:
                    latinIme.mKeyboardSwitcher.requestUpdatingShiftState(latinIme.getCurrentAutoCapsState(),
                            latinIme.getCurrentRecapitalizeState());
                    break;
                case MSG_SHOW_GESTURE_PREVIEW_AND_SET_SUGGESTIONS:
                    if (msg.arg1 == ARG1_NOT_GESTURE_INPUT) {
                        final SuggestedWords suggestedWords = (SuggestedWords) msg.obj;
                        latinIme.setSuggestedWords(suggestedWords);
                    } else {
                        latinIme.showGesturePreviewAndSetSuggestions((SuggestedWords) msg.obj,
                                msg.arg1 == ARG1_DISMISS_GESTURE_FLOATING_PREVIEW_TEXT);
                    }
                    break;
                case MSG_RESUME_SUGGESTIONS:
                    latinIme.mInputLogic.restartSuggestionsOnWordTouchedByCursor(
                            latinIme.mSettings.getCurrent(),
                            latinIme.mKeyboardSwitcher.getCurrentKeyboardScript());
                    break;
                case MSG_REOPEN_DICTIONARIES:
                    // We need to re-evaluate the currently composing word in case the script has
                    // changed.
                    postWaitForDictionaryLoad();
                    latinIme.resetDictionaryFacilitatorIfNecessary();
                    break;
                case MSG_UPDATE_TAIL_BATCH_INPUT_COMPLETED:
                    final SuggestedWords suggestedWords = (SuggestedWords) msg.obj;
                    latinIme.mInputLogic.onUpdateTailBatchInputCompleted(
                            latinIme.mSettings.getCurrent(),
                            suggestedWords, latinIme.mKeyboardSwitcher);
                    latinIme.onTailBatchInputResultShown(suggestedWords);
                    break;
                case MSG_RESET_CACHES:
                    final SettingsValues settingsValues = latinIme.mSettings.getCurrent();
                    if (latinIme.mInputLogic.retryResetCachesAndReturnSuccess(
                            msg.arg1 == ARG1_TRUE /* tryResumeSuggestions */,
                            msg.arg2 /* remainingTries */, this /* handler */)) {
                        // If we were able to reset the caches, then we can reload the keyboard.
                        // Otherwise, we'll do it when we can.
                        latinIme.mKeyboardSwitcher.reloadMainKeyboard();
                    }
                    break;
                case MSG_WAIT_FOR_DICTIONARY_LOAD:
                    Log.i(TAG, "Timeout waiting for dictionary load");
                    break;
                case MSG_DEALLOCATE_MEMORY:
                    latinIme.deallocateMemory();
                    break;
                case MSG_SWITCH_LANGUAGE_AUTOMATICALLY:
                    latinIme.switchToSubtype((InputMethodSubtype) msg.obj);
                    break;
            }
        }

        public void postUpdateSuggestionStrip(final int inputStyle) {
            sendMessageDelayed(obtainMessage(MSG_UPDATE_SUGGESTION_STRIP, inputStyle,
                    0 /* ignored */), mDelayInMillisecondsToUpdateSuggestions);
        }

        public void postReopenDictionaries() {
            sendMessage(obtainMessage(MSG_REOPEN_DICTIONARIES));
        }

        public void postResumeSuggestions(final boolean shouldDelay) {
            final LatinIME latinIme = getOwnerInstance();
            if (latinIme == null) {
                return;
            }
            if (!latinIme.mSettings.getCurrent().needsToLookupSuggestions()) {
                return;
            }
            // Not while dictating. Resuming suggestions re-composes the word at the cursor, which
            // during dictation is a word we just wrote: a composing span appears over it and the
            // text shifts by a character, so what is on screen no longer matches what dictation
            // believes it wrote, and the next correction is refused. The user is speaking, not
            // typing, so there is nothing here for suggestions to help with anyway.
            //
            // A selected word is the exception, and the reason the exception is safe: answering for
            // one composes nothing, so it cannot put a span over dictated text. Selecting a word to
            // fix it is also exactly what someone does mid-dictation.
            if (latinIme.isDictating() && !latinIme.mInputLogic.mConnection.hasSelection()) {
                return;
            }
            removeMessages(MSG_RESUME_SUGGESTIONS);
            final int message = MSG_RESUME_SUGGESTIONS;
            if (shouldDelay) {
                sendMessageDelayed(obtainMessage(message),
                        mDelayInMillisecondsToUpdateSuggestions);
            } else {
                sendMessage(obtainMessage(message));
            }
        }

        public void postResetCaches(final boolean tryResumeSuggestions, final int remainingTries) {
            removeMessages(MSG_RESET_CACHES);
            sendMessage(obtainMessage(MSG_RESET_CACHES, tryResumeSuggestions ? 1 : 0,
                    remainingTries, null));
        }

        public void postWaitForDictionaryLoad() {
            sendMessageDelayed(obtainMessage(MSG_WAIT_FOR_DICTIONARY_LOAD),
                    DELAY_WAIT_FOR_DICTIONARY_LOAD_MILLIS);
        }

        public void cancelWaitForDictionaryLoad() {
            removeMessages(MSG_WAIT_FOR_DICTIONARY_LOAD);
        }

        public boolean hasPendingWaitForDictionaryLoad() {
            return hasMessages(MSG_WAIT_FOR_DICTIONARY_LOAD);
        }

        public void cancelUpdateSuggestionStrip() {
            removeMessages(MSG_UPDATE_SUGGESTION_STRIP);
        }

        public void cancelResumeSuggestions() {
            removeMessages(MSG_RESUME_SUGGESTIONS);
        }

        public boolean hasPendingUpdateSuggestions() {
            return hasMessages(MSG_UPDATE_SUGGESTION_STRIP);
        }

        public boolean hasPendingResumeSuggestions() {
            return hasMessages(MSG_RESUME_SUGGESTIONS);
        }

        public boolean hasPendingReopenDictionaries() {
            return hasMessages(MSG_REOPEN_DICTIONARIES);
        }

        public void postUpdateShiftState() {
            removeMessages(MSG_UPDATE_SHIFT_STATE);
            sendMessageDelayed(obtainMessage(MSG_UPDATE_SHIFT_STATE),
                    mDelayInMillisecondsToUpdateShiftState);
        }

        public void postDeallocateMemory() {
            sendMessageDelayed(obtainMessage(MSG_DEALLOCATE_MEMORY),
                    DELAY_DEALLOCATE_MEMORY_MILLIS);
        }

        public void cancelDeallocateMemory() {
            removeMessages(MSG_DEALLOCATE_MEMORY);
        }

        public boolean hasPendingDeallocateMemory() {
            return hasMessages(MSG_DEALLOCATE_MEMORY);
        }

        public void removeAllMessages() {
            for (int i = 0; i <= MSG_LAST; ++i) {
                removeMessages(i);
            }
        }

        public void showGesturePreviewAndSetSuggestions(final SuggestedWords suggestedWords,
                                                        final boolean dismissGestureFloatingPreviewText) {
            removeMessages(MSG_SHOW_GESTURE_PREVIEW_AND_SET_SUGGESTIONS);
            final int arg1 = dismissGestureFloatingPreviewText
                    ? ARG1_DISMISS_GESTURE_FLOATING_PREVIEW_TEXT
                    : ARG1_SHOW_GESTURE_FLOATING_PREVIEW_TEXT;
            obtainMessage(MSG_SHOW_GESTURE_PREVIEW_AND_SET_SUGGESTIONS, arg1,
                    ARG2_UNUSED, suggestedWords).sendToTarget();
        }

        public void setSuggestions(final SuggestedWords suggestedWords) {
            removeMessages(MSG_SHOW_GESTURE_PREVIEW_AND_SET_SUGGESTIONS);
            obtainMessage(MSG_SHOW_GESTURE_PREVIEW_AND_SET_SUGGESTIONS,
                    ARG1_NOT_GESTURE_INPUT, ARG2_UNUSED, suggestedWords).sendToTarget();
        }

        public void showTailBatchInputResult(final SuggestedWords suggestedWords) {
            obtainMessage(MSG_UPDATE_TAIL_BATCH_INPUT_COMPLETED, suggestedWords).sendToTarget();
        }

        public void postSwitchLanguage(final InputMethodSubtype subtype) {
            obtainMessage(MSG_SWITCH_LANGUAGE_AUTOMATICALLY, subtype).sendToTarget();
        }

        // Working variables for the following methods.
        private boolean mIsOrientationChanging;
        private boolean mPendingSuccessiveImsCallback;
        private boolean mHasPendingStartInput;
        private boolean mHasPendingFinishInputView;
        private boolean mHasPendingFinishInput;
        private EditorInfo mAppliedEditorInfo;

        public void startOrientationChanging() {
            removeMessages(MSG_PENDING_IMS_CALLBACK);
            resetPendingImsCallback();
            mIsOrientationChanging = true;
            final LatinIME latinIme = getOwnerInstance();
            if (latinIme == null) {
                return;
            }
            if (latinIme.isInputViewShown()) {
                latinIme.mKeyboardSwitcher.saveKeyboardState();
            }
        }

        private void resetPendingImsCallback() {
            mHasPendingFinishInputView = false;
            mHasPendingFinishInput = false;
            mHasPendingStartInput = false;
        }

        private void executePendingImsCallback(final LatinIME latinIme, final EditorInfo editorInfo,
                                               boolean restarting) {
            if (mHasPendingFinishInputView) {
                latinIme.onFinishInputViewInternal(mHasPendingFinishInput);
            }
            if (mHasPendingFinishInput) {
                latinIme.onFinishInputInternal();
            }
            if (mHasPendingStartInput) {
                latinIme.onStartInputInternal(editorInfo, restarting);
            }
            resetPendingImsCallback();
        }

        public void onStartInput(final EditorInfo editorInfo, final boolean restarting) {
            if (hasMessages(MSG_PENDING_IMS_CALLBACK)) {
                // Typically this is the second onStartInput after orientation changed.
                mHasPendingStartInput = true;
            } else {
                if (mIsOrientationChanging && restarting) {
                    // This is the first onStartInput after orientation changed.
                    mIsOrientationChanging = false;
                    mPendingSuccessiveImsCallback = true;
                }
                final LatinIME latinIme = getOwnerInstance();
                if (latinIme != null) {
                    executePendingImsCallback(latinIme, editorInfo, restarting);
                    latinIme.onStartInputInternal(editorInfo, restarting);
                }
            }
        }

        public void onStartInputView(final EditorInfo editorInfo, final boolean restarting) {
            if (hasMessages(MSG_PENDING_IMS_CALLBACK)
                    && KeyboardId.Companion.equivalentEditorInfoForKeyboard(editorInfo, mAppliedEditorInfo)) {
                // Typically this is the second onStartInputView after orientation changed.
                resetPendingImsCallback();
            } else {
                if (mPendingSuccessiveImsCallback) {
                    // This is the first onStartInputView after orientation changed.
                    mPendingSuccessiveImsCallback = false;
                    resetPendingImsCallback();
                    sendMessageDelayed(obtainMessage(MSG_PENDING_IMS_CALLBACK),
                            PENDING_IMS_CALLBACK_DURATION_MILLIS);
                }
                final LatinIME latinIme = getOwnerInstance();
                if (latinIme != null) {
                    executePendingImsCallback(latinIme, editorInfo, restarting);
                    latinIme.onStartInputViewInternal(editorInfo, restarting);
                    mAppliedEditorInfo = editorInfo;
                }
                cancelDeallocateMemory();
            }
        }

        public void onFinishInputView(final boolean finishingInput) {
            if (hasMessages(MSG_PENDING_IMS_CALLBACK)) {
                // Typically this is the first onFinishInputView after orientation changed.
                mHasPendingFinishInputView = true;
            } else {
                final LatinIME latinIme = getOwnerInstance();
                if (latinIme != null) {
                    latinIme.onFinishInputViewInternal(finishingInput);
                    mAppliedEditorInfo = null;
                }
                if (!hasPendingDeallocateMemory()) {
                    postDeallocateMemory();
                }
            }
        }

        public void onFinishInput() {
            if (hasMessages(MSG_PENDING_IMS_CALLBACK)) {
                // Typically this is the first onFinishInput after orientation changed.
                mHasPendingFinishInput = true;
            } else {
                final LatinIME latinIme = getOwnerInstance();
                if (latinIme != null) {
                    executePendingImsCallback(latinIme, null, false);
                    latinIme.onFinishInputInternal();
                }
            }
        }
    }

    // Loading the native library eagerly to avoid unexpected UnsatisfiedLinkError at the initial
    // JNI call as much as possible.
    static {
        JniUtils.loadNativeLibrary();
    }

    public LatinIME() {
        super();
        mSettings = Settings.getInstance();
        mKeyboardSwitcher = KeyboardSwitcher.getInstance();
        mStatsUtilsManager = StatsUtilsManager.getInstance();
        mKeyboardActionListener = new KeyboardActionListenerImpl(this, mInputLogic);
        mIsHardwareAcceleratedDrawingEnabled = this.enableHardwareAcceleration();
        Log.i(TAG, "Hardware accelerated drawing: " + mIsHardwareAcceleratedDrawingEnabled);
    }

    @Override
    public void onCreate() {
        // Recording speech in the log is for reproducing a fault, not a state to be left in. Off
        // again whenever the keyboard starts, so forgetting to turn it back off costs one session
        // rather than every session after it. Cleared before the settings listener starts, so this
        // is the value everything else reads.
        KtxKt.prefs(this).edit().putBoolean(DebugSettings.PREF_LOG_DICTATED_TEXT, false).apply();
        // and notification sounds a previous process muted for long form and died holding
        mNotificationSoundMute = new NotificationSoundMute(this);
        mNotificationSoundMute.restore();
        mSettings.startListener();
        KeyboardIconsSet.Companion.getInstance().loadIcons(this);
        mRichImm = RichInputMethodManager.getInstance();
        AudioAndHapticFeedbackManager.init(this);
        AccessibilityUtils.init(this);
        mStatsUtilsManager.onCreate(this, mDictionaryFacilitator);
        mDisplayContext = KtxKt.getDisplayContext(this);
        KeyboardSwitcher.init(this);
        super.onCreate();

        loadSettings();
        mClipboardHistoryManager.onCreate();
        mHandler.onCreate();
        if (FoldableUtils.INSTANCE.isFoldable())
            foldableObserver = new FoldableUtils.FoldableObserver(this);

        // Register to receive ringer mode change.
        final IntentFilter filter = new IntentFilter();
        filter.addAction(AudioManager.RINGER_MODE_CHANGED_ACTION);
        registerReceiver(mRingerModeChangeReceiver, filter);

        // Register to receive installation and removal of a dictionary pack.
        final IntentFilter packageFilter = new IntentFilter();
        packageFilter.addAction(Intent.ACTION_PACKAGE_ADDED);
        packageFilter.addAction(Intent.ACTION_PACKAGE_REMOVED);
        packageFilter.addDataScheme(SCHEME_PACKAGE);
        registerReceiver(mDictionaryPackInstallReceiver, packageFilter);

        final IntentFilter newDictFilter = new IntentFilter();
        newDictFilter.addAction(DictionaryPackConstants.NEW_DICTIONARY_INTENT_ACTION);
        // RECEIVER_EXPORTED is necessary because apparently Android 15 (and others?) don't recognize if the sender and receiver are the same app, see https://github.com/HeliBorg/HeliBoard/pull/1756
        ContextCompat.registerReceiver(this, mDictionaryPackInstallReceiver, newDictFilter, ContextCompat.RECEIVER_EXPORTED);

        final IntentFilter dictDumpFilter = new IntentFilter();
        dictDumpFilter.addAction(DictionaryDumpBroadcastReceiver.DICTIONARY_DUMP_INTENT_ACTION);
        ContextCompat.registerReceiver(this, mDictionaryDumpBroadcastReceiver, dictDumpFilter, ContextCompat.RECEIVER_NOT_EXPORTED);

        final IntentFilter restartAfterUnlockFilter = new IntentFilter();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N)
            restartAfterUnlockFilter.addAction(Intent.ACTION_USER_UNLOCKED);
        registerReceiver(mRestartAfterDeviceUnlockReceiver, restartAfterUnlockFilter);

        StatsUtils.onCreate(mSettings.getCurrent(), mRichImm);
    }

    private void loadSettings() {
        final Locale locale = mRichImm.getCurrentSubtypeLocale();
        final EditorInfo editorInfo = getCurrentInputEditorInfo();
        final InputAttributes inputAttributes = new InputAttributes(
                editorInfo, isFullscreenMode(), getPackageName());
        mSettings.loadSettings(this, locale, inputAttributes);
        final SettingsValues currentSettingsValues = mSettings.getCurrent();
        AudioAndHapticFeedbackManager.getInstance().onSettingsChanged(currentSettingsValues);
        // This method is called on startup and language switch, before the new layout has
        // been displayed. Opening dictionaries never affects responsivity as dictionaries are
        // asynchronously loaded.
        if (!mHandler.hasPendingReopenDictionaries()) {
            resetDictionaryFacilitatorIfNecessary();
        }
        refreshPersonalizationDictionarySession(currentSettingsValues);
        mInputLogic.mSuggest.clearNextWordSuggestionsCache();
        mInputLogic.updateEmojiDictionary(locale);
        mStatsUtilsManager.onLoadSettings(this, currentSettingsValues);
    }

    private void refreshPersonalizationDictionarySession(
            final SettingsValues currentSettingsValues) {
        if (!currentSettingsValues.mUsePersonalizedDicts) {
            // Remove user history dictionaries.
            PersonalizationHelper.removeAllUserHistoryDictionaries(this);
            mDictionaryFacilitator.clearUserHistoryDictionary(this);
        }
    }

    // Note that this method is called from a non-UI thread.
    @Override
    public void onUpdateMainDictionaryAvailability(final boolean isMainDictionaryAvailable) {
        final MainKeyboardView mainKeyboardView = mKeyboardSwitcher.getMainKeyboardView();
        if (mainKeyboardView != null) {
            mainKeyboardView.setMainDictionaryAvailability(isMainDictionaryAvailable);
        }
        if (mHandler.hasPendingWaitForDictionaryLoad()) {
            mHandler.cancelWaitForDictionaryLoad();
            mHandler.postResumeSuggestions(false /* shouldDelay */);
        }
    }

    void resetDictionaryFacilitatorIfNecessary() {
        final Locale subtypeSwitcherLocale = mRichImm.getCurrentSubtypeLocale();
        final Locale subtypeLocale;
        if (subtypeSwitcherLocale == null) {
            // This happens in very rare corner cases - for example, immediately after a switch
            // to LatinIME has been requested, about a frame later another switch happens. In this
            // case, we are about to go down but we still don't know it, however the system tells
            // us there is no current subtype.
            Log.e(TAG, "System is reporting no current subtype.");
            subtypeLocale = ConfigurationCompatKt.locale(getResources().getConfiguration());
        } else {
            subtypeLocale = subtypeSwitcherLocale;
        }
        final ArrayList<Locale> locales = new ArrayList<>();
        locales.add(subtypeLocale);
        locales.addAll(mSettings.getCurrent().mSecondaryLocales);
        if (mDictionaryFacilitator.usesSameSettings(
                locales,
                mSettings.getCurrent().mUseContactsDictionary,
                mSettings.getCurrent().mUseAppsDictionary,
                mSettings.getCurrent().mUsePersonalizedDicts
        )) {
            return;
        }
        resetDictionaryFacilitator(subtypeLocale);
    }

    /**
     * Reset the facilitator by loading dictionaries for the given locale and
     * the current settings values.
     *
     * @param locale the locale
     */
    // TODO: make sure the current settings always have the right locales, and read from them.
    private void resetDictionaryFacilitator(@NonNull final Locale locale) {
        final SettingsValues settingsValues = mSettings.getCurrent();
        try {
            mDictionaryFacilitator.resetDictionaries(this, locale,
                settingsValues.mUseContactsDictionary, settingsValues.mUseAppsDictionary,
                settingsValues.mUsePersonalizedDicts, false, "", this);
        } catch (Throwable e) {
            // this should not happen, but in case it does we at least want to show a keyboard
            Log.e(TAG, "Could not reset dictionary facilitator, please fix ASAP", e);
        }
        mInputLogic.mSuggest.setAutoCorrectionThreshold(settingsValues.mAutoCorrectionThreshold);
    }

    /**
     * Reset suggest by loading the main dictionary of the current locale.
     */
    /* package private */ void resetSuggestMainDict() {
        final SettingsValues settingsValues = mSettings.getCurrent();
        mDictionaryFacilitator.resetDictionaries(this, mDictionaryFacilitator.getMainLocale(),
                settingsValues.mUseContactsDictionary, settingsValues.mUseAppsDictionary,
                settingsValues.mUsePersonalizedDicts, true, "", this);
        mKeyboardSwitcher.setThemeNeedsReload(); // necessary for emoji search
        EmojiPalettesView.closeDictionaryFacilitator();
        EmojiSearchActivity.Companion.closeDictionaryFacilitator();
    }

    // used for debug
    public String getLocaleAndConfidenceInfo() {
        return mDictionaryFacilitator.localesAndConfidences();
    }

    @Override
    public void onDestroy() {
        // a leaked recognizer keeps the service binding and the mic indicator alive
        if (mVoiceInputController != null) {
            mVoiceInputController.release();
            mVoiceInputController = null;
        }
        if (mNotificationSoundMute != null) mNotificationSoundMute.restore();
        mClipboardHistoryManager.onDestroy();
        mDictionaryFacilitator.closeDictionaries();
        mSettings.onDestroy();
        if (foldableObserver != null)
            foldableObserver.unregister(this);
        unregisterReceiver(mRingerModeChangeReceiver);
        unregisterReceiver(mDictionaryPackInstallReceiver);
        unregisterReceiver(mDictionaryDumpBroadcastReceiver);
        unregisterReceiver(mRestartAfterDeviceUnlockReceiver);
        mStatsUtilsManager.onDestroy(this /* context */);
        super.onDestroy();
        mHandler.removeCallbacksAndMessages(null);
        deallocateMemory();
    }

    private boolean isImeSuppressedByHardwareKeyboard() {
        final KeyboardSwitcher switcher = KeyboardSwitcher.getInstance();
        return !onEvaluateInputViewShown() && switcher.isImeSuppressedByHardwareKeyboard(
                mSettings.getCurrent(), switcher.getKeyboardSwitchState());
    }

    @Override
    public void onConfigurationChanged(final Configuration conf) {
        SettingsValues settingsValues = mSettings.getCurrent();
        Log.i(TAG, "onConfigurationChanged");
        SubtypeSettings.INSTANCE.reloadSystemLocales(this);
        if (settingsValues.mDisplayOrientation != conf.orientation) {
            mHandler.startOrientationChanging();
            mInputLogic.onOrientationChange(mSettings.getCurrent());
        }
        if (settingsValues.mHasHardwareKeyboard != Settings.readHasHardwareKeyboard(conf)) {
            // If the state of having a hardware keyboard changed, then we want to reload the
            // settings to adjust for that.
            // TODO: we should probably do this unconditionally here, rather than only when we
            // have a change in hardware keyboard configuration.
            loadSettings();
            if (isImeSuppressedByHardwareKeyboard()) {
                // We call cleanupInternalStateForFinishInput() because it's the right thing to do;
                // however, it seems at the moment the framework is passing us a seemingly valid
                // but actually non-functional InputConnection object. So if this bug ever gets
                // fixed we'll be able to remove the composition, but until it is this code is
                // actually not doing much.
                cleanupInternalStateForFinishInput();
            }
        }
        // KeyboardSwitcher will check by itself if theme update is necessary
        mKeyboardSwitcher.updateKeyboardTheme(KtxKt.getDisplayContext(this));
        super.onConfigurationChanged(conf);
    }

    @Override
    public void onInitializeInterface() {
        mDisplayContext = KtxKt.getDisplayContext(this);
        Log.d(TAG, "onInitializeInterface");
        mKeyboardSwitcher.updateKeyboardTheme(mDisplayContext);
    }

    @Override
    public View onCreateInputView() {
        StatsUtils.onCreateInputView();
        return mKeyboardSwitcher.onCreateInputView(KtxKt.getDisplayContext(this), mIsHardwareAcceleratedDrawingEnabled);
    }

    @Override
    public void setInputView(final View view) {
        super.setInputView(view);
        mInputView = view;
        mInsetsUpdater = ViewOutlineProviderUtilsKt.setInsetsOutlineProvider(view);
        KtxKt.updateSoftInputWindowLayoutParameters(this, mInputView);
        updateSuggestionStripView(view);
    }

    public void updateSuggestionStripView(View view) {
        mSuggestionStripView = mSettings.getCurrent().mToolbarMode == ToolbarMode.HIDDEN || isEmojiSearch()?
                        null : view.findViewById(R.id.suggestion_strip_view);
        if (hasSuggestionStripView()) {
            mSuggestionStripView.setRtl(mRichImm.getCurrentSubtype().isRtlSubtype());
            mSuggestionStripView.setListener(this, view);
        }
    }

    @Override
    public void setCandidatesView(final View view) {
        // To ensure that CandidatesView will never be set.
    }

    @Override
    public void onStartInput(final EditorInfo editorInfo, final boolean restarting) {
        mHandler.onStartInput(editorInfo, restarting);
    }

    @Override
    public void onStartInputView(final EditorInfo editorInfo, final boolean restarting) {
        mHandler.onStartInputView(editorInfo, restarting);
        mStatsUtilsManager.onStartInputView();
    }

    @Override
    public void onFinishInputView(final boolean finishingInput) {
        StatsUtils.onFinishInputView();
        mHandler.onFinishInputView(finishingInput);
        mStatsUtilsManager.onFinishInputView();
        mGestureConsumer = GestureConsumer.NULL_GESTURE_CONSUMER;
        BackgroundGatheringCache.saveOrClear(this);
    }

    @Override
    public void onFinishInput() {
        mHandler.onFinishInput();
        BackgroundGatheringCache.saveOrClear(this);
    }

    @Override
    public void onCurrentInputMethodSubtypeChanged(final InputMethodSubtype subtype) {
        // Note that the calling sequence of onCreate() and onCurrentInputMethodSubtypeChanged()
        // is not guaranteed. It may even be called at the same time on a different thread.
        if (subtype.hashCode() == 0x7000000f) {
            // For some reason sometimes the system wants to set the dummy subtype, which messes with the currently enabled subtype.
            // Now that the dummy subtype has a fixed id, we can easily avoid enabling it.
            return;
        }
        InputMethodSubtype oldSubtype = mRichImm.getCurrentSubtype().getRawSubtype();
        if (subtype.equals(oldSubtype)) {
            // onStartInput may be called more than once, resulting in duplicate subtype switches
            return;
        }

        mSubtypeState.onSubtypeChanged(oldSubtype, subtype);
        StatsUtils.onSubtypeChanged(oldSubtype, subtype);
        mRichImm.onSubtypeChanged(subtype);
        mInputLogic.onSubtypeChanged(SubtypeLocaleUtils.getCombiningRulesExtraValue(subtype),
                mSettings.getCurrent());
        loadKeyboard();
        if (hasSuggestionStripView()) {
            mSuggestionStripView.setRtl(mRichImm.getCurrentSubtype().isRtlSubtype());
        }
        mSettings.saveSubtypeForApp(mRichImm.getCurrentSubtype(), getCurrentInputEditorInfo().packageName);
    }

    /** alias to onCurrentInputMethodSubtypeChanged with a better name, as it's also used for internal switching */
    public void switchToSubtype(final InputMethodSubtype subtype) {
        onCurrentInputMethodSubtypeChanged(subtype);
    }

    private void onStartInputInternal(final EditorInfo editorInfo, final boolean restarting) {
        super.onStartInput(editorInfo, restarting);
        if (isDictating() && editorInfo != null) onInputRestartedDuringDictation(editorInfo);

        final RichInputMethodSubtype subtypeForApp = editorInfo == null
            ? null :
            mSettings.getSubtypeForApp(editorInfo.packageName);
        final List<Locale> hintLocales = EditorInfoCompatUtils.getHintLocales(editorInfo);
        final InputMethodSubtype subtypeForLocales = mSubtypeState.getSubtypeForLocales(mRichImm, hintLocales, subtypeForApp);
        if (subtypeForLocales != null) {
            // found a better subtype using hint locales and saved-per-app subtype, that we should switch to.
            mHandler.postSwitchLanguage(subtypeForLocales);
        }
    }

    /**
     * Input has restarted while a session is running. Decide whether it goes on here.
     *
     * Focus leaving the field being dictated into -- a Tab in a form, usually -- ends the session
     * now rather than at onFinishInputView, a third of a second later: in between, the engine's next
     * partial would be written into whatever field comes next. Nothing is carried over; the next
     * field starts with no dictation and an empty record.
     *
     * A native form restarts input straight into the next field with its real type, no TYPE_NULL in
     * between, so leftTheField cannot see that move. A field dictation refuses is ended on regardless
     * of whether it is a new one: on 2026-10-02 a username field's dictation carried on into the
     * password field below it and wrote there.
     *
     * While the keyboard is hidden the rules are different, because the app is between states
     * rather than the user moving: see {@link VoiceSessionPolicy#hiddenRestart}.
     */
    private void onInputRestartedDuringDictation(@NonNull final EditorInfo editorInfo) {
        final VoiceSessionPolicy.Refusal refusedHere = dictationRefusal(editorInfo);
        if (refusedHere != null) {
            endVoiceInputHere("focus moved to a refused field (" + refusedHere + ")");
            return;
        }
        final VoiceSessionPolicy.FieldIdentity field = VoiceSessionPolicy.FieldIdentity.Companion.of(editorInfo);
        if (mVoiceHidden) {
            switch (VoiceSessionPolicy.INSTANCE.hiddenRestart(mVoiceField, field)) {
                case NO_EDITOR:
                    Log.i(TAG, "no editor while the keyboard is hidden; still waiting for the field");
                    return;
                case SAME_FIELD:
                    return; // the view coming back is what resumes it
                case OTHER_FIELD:
                    endVoiceInputHere("focus moved to another field while the keyboard was hidden");
                    return;
            }
        }
        if (VoiceSessionPolicy.INSTANCE.leftTheField(editorInfo.inputType)) {
            endVoiceInputHere("left the field");
            return;
        }
        // the session goes on here: a restart of the same field, or one this cannot tell apart
        mVoiceField = field;
        freezeForFieldRestart();
    }

    /**
     * The app restarted the field under a running session. Messaging apps do it on Send, emptying
     * the box: the words already streamed are gone with the message, and deleting by our record of
     * them would be refused at best. Freeze them so the rest of the utterance is written as new
     * words. The provisional mark comes off only if the field still ends with it, which a field
     * restarted without a change does.
     */
    private void freezeForFieldRestart() {
        freezeVoiceTextForUserInput(false);
    }

    /** End the session and forget what it wrote: the field it belonged to is no longer the one in front. */
    private void endVoiceInputHere(@NonNull final String reason) {
        cancelVoiceInput(reason);
        mVoiceStreamed.setLength(0);
        mVoiceFrozen.setLength(0);
        mVoiceStreamedProvisional = false;
        mVoiceFrozenEndDropped = false;
    }

    /**
     * The keyboard is going away, by one of the three routes the framework has for it.
     *
     * Short form ends here, as it does on anything. Long form waits {@link VoiceSessionPolicy#HIDE_GRACE_MS}
     * first, because apps hide and re-show the keyboard on the same field in passing: Facebook did
     * it three times in one morning on 2026-10-10, each one a touch in the conversation, each one
     * answered with "cancelling voice input: finish input view" and a session the user had to start
     * again. Whatever the engine sends in the meantime is held, and written once the field is back
     * or dropped with the session -- it must not be written while the app is between fields.
     */
    private void onKeyboardGoneDuringDictation(@NonNull final String reason) {
        if (!isDictating()) return;
        if (!mVoiceInputController.getLongForm()) {
            cancelVoiceInput(reason);
            return;
        }
        if (mVoiceHidden) return; // the first hide's clock stands
        mVoiceHidden = true;
        mVoiceHiddenAt = SystemClock.uptimeMillis();
        Log.i(TAG, "keyboard gone (" + reason + "): long-form dictation waits "
                + VoiceSessionPolicy.HIDE_GRACE_MS + " ms for it to come back");
        mHandler.postDelayed(mVoiceHiddenExpiry, VoiceSessionPolicy.HIDE_GRACE_MS);
    }

    private void onVoiceHiddenExpiry() {
        if (!mVoiceHidden) return;
        mVoiceHidden = false;
        mVoiceHeld.clear();
        cancelVoiceInput("keyboard still hidden after " + VoiceSessionPolicy.HIDE_GRACE_MS + " ms");
    }

    /**
     * The keyboard's view is back while a session waits for it. On the same field the session
     * carries on, with whatever the engine sent meanwhile written now, in order. Anywhere else it
     * ends; with no editor at all it keeps waiting, since the field may still follow.
     */
    private void resumeVoiceInputAfterHide(@NonNull final EditorInfo editorInfo) {
        final VoiceSessionPolicy.FieldIdentity field = VoiceSessionPolicy.FieldIdentity.Companion.of(editorInfo);
        switch (VoiceSessionPolicy.INSTANCE.hiddenRestart(mVoiceField, field)) {
            case NO_EDITOR:
                return;
            case OTHER_FIELD:
                endVoiceInputHere("keyboard back on another field");
                return;
            case SAME_FIELD:
                break;
        }
        mHandler.removeCallbacks(mVoiceHiddenExpiry);
        mVoiceHidden = false;
        Log.i(TAG, "keyboard back on the same field after " + (SystemClock.uptimeMillis() - mVoiceHiddenAt)
                + " ms; dictation continues with " + mVoiceHeld.size() + " held payload(s)");
        // the restart's own cursor reports are the app's, not the user moving the caret
        mVoiceInputLastWrite = SystemClock.uptimeMillis();
        showDictationUi();
        // a hide is often a Send, and the field back is then an empty one
        freezeForFieldRestart();
        final ArrayList<Pair<String, Boolean>> held = new ArrayList<>(mVoiceHeld);
        mVoiceHeld.clear();
        for (final Pair<String, Boolean> payload : held) streamVoiceText(payload.first, payload.second);
    }

    /**
     * Keep the engine's text for a hidden keyboard. A partial resends the whole utterance, so it
     * replaces the unfinalised payload before it; a final closes its utterance and stays, and the
     * partials of the next one queue behind it.
     */
    private void holdVoiceText(@NonNull final String rawText, final boolean finalised) {
        final int last = mVoiceHeld.size() - 1;
        if (last >= 0 && !mVoiceHeld.get(last).second) mVoiceHeld.remove(last);
        mVoiceHeld.add(new Pair<>(rawText, finalised));
    }

    void onStartInputViewInternal(final EditorInfo editorInfo, final boolean restarting) {
        super.onStartInputView(editorInfo, restarting);
        // the message was about the field the user has just left
        clearDictationError();

        setGestureDataGatheringMode(editorInfo, restarting);

        mDictionaryFacilitator.onStartInput();
        // Switch to the null consumer to handle cases leading to early exit below, for which we
        // also wouldn't be consuming gesture data.
        mGestureConsumer = GestureConsumer.NULL_GESTURE_CONSUMER;
        mRichImm.refreshSubtypeCaches();
        final KeyboardSwitcher switcher = mKeyboardSwitcher;

        // If we are starting input in a different text field from before, we'll have to reload
        // settings, so currentSettingsValues can't be final.
        SettingsValues currentSettingsValues = mSettings.getCurrent();
        boolean inputTypeChanged = !currentSettingsValues.isSameInputType(editorInfo);
        boolean isDifferentTextField = !restarting || inputTypeChanged;

        // we want to reload the settings before calling updateKeyboardTheme, because updateKeyboardTheme reads SettingsValues.mToolbarMode
        if (isDifferentTextField || !currentSettingsValues.hasSameOrientation(getResources().getConfiguration())) {
            loadSettings();
            if (hasSuggestionStripView())
                mSuggestionStripView.updateVoiceKey();
        }

        switcher.updateKeyboardTheme(mDisplayContext);
        MainKeyboardView mainKeyboardView = switcher.getMainKeyboardView();
        currentSettingsValues = mSettings.getCurrent(); // settingsValues may have been reloaded

        if (editorInfo == null) {
            Log.e(TAG, "Null EditorInfo in onStartInputView()");
            if (DebugFlags.DEBUG_ENABLED) {
                throw new NullPointerException("Null EditorInfo in onStartInputView()");
            }
            return;
        }
        Log.i(TAG, (restarting ? "Res" : "S") +"tarting input. Cursor position = " + editorInfo.initialSelStart + "," + editorInfo.initialSelEnd);
        if (DebugFlags.DEBUG_ENABLED) {
            EditorInfoCompatUtils.INSTANCE.debugLog(editorInfo, TAG);
        }

        // In landscape mode, this method gets called without the input view being created.
        if (mainKeyboardView == null) {
            return;
        }

        // Update to a gesture consumer with the current editor and IME state.
        mGestureConsumer = GestureConsumer.newInstance(editorInfo,
                mInputLogic.getPrivateCommandPerformer(),
                mRichImm.getCurrentSubtypeLocale(),
                switcher.getKeyboard());

        // Forward this event to the accessibility utilities, if enabled.
        final AccessibilityUtils accessUtils = AccessibilityUtils.Companion.getInstance();
        if (accessUtils.isTouchExplorationEnabled()) {
            accessUtils.onStartInputViewInternal(mainKeyboardView, editorInfo, restarting);
        }

        StatsUtils.onStartInputView(editorInfo.inputType,
                Settings.getValues().mDisplayOrientation,
                !isDifferentTextField);

        // The EditorInfo might have a flag that affects fullscreen mode.
        // Note: This call should be done by InputMethodService?
        updateFullscreenMode();

        // ALERT: settings have not been reloaded and there is a chance they may be stale.
        // In the practice, if it is, we should have gotten onConfigurationChanged so it should
        // be fine, but this is horribly confusing and must be fixed AS SOON AS POSSIBLE.

        // In some cases the input connection has not been reset yet and we can't access it. In
        // this case we will need to call loadKeyboard() later, when it's accessible, so that we
        // can go into the correct mode, so we need to do some housekeeping here.
        final boolean needToCallLoadKeyboardLater;
        final Suggest suggest = mInputLogic.mSuggest;
        if (!isImeSuppressedByHardwareKeyboard()) {
            // The app calling setText() has the effect of clearing the composing
            // span, so we should reset our state unconditionally, even if restarting is true.
            // We also tell the input logic about the combining rules for the current subtype, so
            // it can adjust its combiners if needed.
            mInputLogic.startInput(mRichImm.getCombiningRulesExtraValueOfCurrentSubtype(), currentSettingsValues);

            resetDictionaryFacilitatorIfNecessary();

            // TODO[IL]: Can the following be moved to InputLogic#startInput?
            if (!mInputLogic.mConnection.resetCachesUponCursorMoveAndReturnSuccess(
                    editorInfo.initialSelStart, editorInfo.initialSelEnd,
                    false /* shouldFinishComposition */)) {
                // Sometimes, while rotating, for some reason the framework tells the app we are not
                // connected to it and that means we can't refresh the cache. In this case, schedule
                // a refresh later.
                // We try resetting the caches up to 5 times before giving up.
                mHandler.postResetCaches(isDifferentTextField, 5 /* remainingTries */);
                // mLastSelection{Start,End} are reset later in this method, no need to do it here
                needToCallLoadKeyboardLater = true;
            } else {
                // When rotating, and when input is starting again in a field from where the focus
                // didn't move (the keyboard having been closed with the back key),
                // initialSelStart and initialSelEnd sometimes are lying. Make a best effort to
                // work around this bug.
                mInputLogic.mConnection.tryFixIncorrectCursorPosition();
                if (mInputLogic.mConnection.isCursorTouchingWord(currentSettingsValues.mSpacingAndPunctuations, true)) {
                    mHandler.postResumeSuggestions(true /* shouldDelay */);
                }
                needToCallLoadKeyboardLater = false;
            }
        } else {
            // If we have a hardware keyboard we don't need to call loadKeyboard later anyway.
            needToCallLoadKeyboardLater = false;
        }

        if (isDifferentTextField) {
            mainKeyboardView.closing();
            suggest.setAutoCorrectionThreshold(currentSettingsValues.mAutoCorrectionThreshold);
            switcher.reloadMainKeyboard();
            if (needToCallLoadKeyboardLater) {
                // If we need to call loadKeyboard again later, we need to save its state now. The
                // later call will be done in #retryResetCaches.
                switcher.saveKeyboardState();
            }
        } else if (restarting) {
            // TODO: Come up with a more comprehensive way to reset the keyboard layout when
            // a keyboard layout set doesn't get reloaded in this method.
            switcher.resetKeyboardStateToAlphabet(getCurrentAutoCapsState(), getCurrentRecapitalizeState());
            // In apps like Talk, we come here when the text is sent and the field gets emptied and
            // we need to re-evaluate the shift state, but not the whole layout which would be
            // disruptive.
            // Space state must be updated before calling updateShiftState
            switcher.requestUpdatingShiftState(getCurrentAutoCapsState(), getCurrentRecapitalizeState());
        }
        // Set neutral suggestions and show the toolbar if the "Auto show toolbar" setting is enabled.
        if (!mHandler.hasPendingResumeSuggestions()) {
            mHandler.cancelUpdateSuggestionStrip();
            setNeutralSuggestionStrip();
            if (hasSuggestionStripView() && currentSettingsValues.mAutoShowToolbar && !tryShowClipboardSuggestion()) {
                mSuggestionStripView.setToolbarVisibility(true);
            }
        }

        mainKeyboardView.setMainDictionaryAvailability(mDictionaryFacilitator.hasAtLeastOneInitializedMainDictionary());
        mainKeyboardView.setKeyPreviewPopupEnabled(currentSettingsValues.mKeyPreviewPopupOn);
        mainKeyboardView.setSlidingKeyInputPreviewEnabled(currentSettingsValues.mSlidingKeyInputPreviewEnabled);
        mainKeyboardView.setGestureHandlingEnabledByUser(
                currentSettingsValues.mGestureInputEnabled,
                currentSettingsValues.mGestureTrailEnabled,
                currentSettingsValues.mGestureFloatingPreviewTextEnabled);

        if (TRACE) Debug.startMethodTracing("/data/trace/latinime");

        // A long-form session waiting for a hidden keyboard: the view is back, on some field
        if (mVoiceHidden && isDictating()) resumeVoiceInputAfterHide(editorInfo);
    }

    @Override
    public void onWindowShown() {
        super.onWindowShown();
        if (isInputViewShown()) {
            if (mInputView != null && Settings.getValues().mIsFloatingKeyboard)
                FloatingKeyboardUtils.setFloating(mInputView);
            setNavigationBarColor();
            workaroundForHuaweiStatusBarIssue();
        }
    }

    @Override
    public void onWindowHidden() {
        super.onWindowHidden();
        Log.i(TAG, "onWindowHidden");
        onKeyboardGoneDuringDictation("window hidden");
        final MainKeyboardView mainKeyboardView = mKeyboardSwitcher.getMainKeyboardView();
        if (mainKeyboardView != null) {
            mainKeyboardView.closing();
        }
        clearNavigationBarColor();
    }

    void onFinishInputInternal() {
        super.onFinishInput();
        Log.i(TAG, "onFinishInput");
        onKeyboardGoneDuringDictation("finish input");

        mDictionaryFacilitator.onFinishInput();
        final MainKeyboardView mainKeyboardView = mKeyboardSwitcher.getMainKeyboardView();
        if (mainKeyboardView != null) {
            mainKeyboardView.closing();
        }
    }

    void onFinishInputViewInternal(final boolean finishingInput) {
        super.onFinishInputView(finishingInput);
        Log.i(TAG, "onFinishInputView");
        onKeyboardGoneDuringDictation("finish input view");
        clearDictationError();
        cleanupInternalStateForFinishInput();
    }

    private void cleanupInternalStateForFinishInput() {
        // Remove pending messages related to update suggestions
        mHandler.cancelUpdateSuggestionStrip();
        // Should do the following in onFinishInputInternal but until JB MR2 it's not called :(
        mInputLogic.finishInput();
        mKeyboardActionListener.resetMetaState();
    }

    protected void deallocateMemory() {
        mKeyboardSwitcher.deallocateMemory();
    }

    @Override
    public void onUpdateSelection(final int oldSelStart, final int oldSelEnd,
                                  final int newSelStart, final int newSelEnd,
                                  final int composingSpanStart, final int composingSpanEnd) {
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd,
                composingSpanStart, composingSpanEnd);
        // Our own dictation writes come back here as belated expected updates, and must not cancel
        // the dictation that produced them. Only a move we did not cause means the user or the app
        // went somewhere else, and dictating into that would put text where nobody is looking.
        if (mVoiceInputController != null && mVoiceInputController.isActive()
                && VoiceSessionPolicy.INSTANCE.cursorMoveEndsDictation(
                        SystemClock.uptimeMillis() - mVoiceInputLastWrite)
                && (oldSelStart != newSelStart || oldSelEnd != newSelEnd)
                && !mInputLogic.mConnection.isBelatedExpectedUpdate(oldSelStart, newSelStart,
                        oldSelEnd, newSelEnd, composingSpanStart, composingSpanEnd)) {
            if (keepsTypingDuringDictation()) {
                // Long form carries on wherever the user put the cursor, but what it already wrote
                // is no longer in front of it. Until 2026-11-28 nothing happened here: the next
                // partial found the field not ending with its words, and the rest of the utterance
                // was appended at the tap with the session dropped to finals only.
                freezeVoiceText();
            } else {
                cancelVoiceInput("external cursor move");
            }
        }
        if (DebugFlags.DEBUG_ENABLED) {
            Log.i(TAG, "onUpdateSelection: oss=" + oldSelStart + ", ose=" + oldSelEnd
                    + ", nss=" + newSelStart + ", nse=" + newSelEnd
                    + ", cs=" + composingSpanStart + ", ce=" + composingSpanEnd);
        }

        // This call happens whether our view is displayed or not, but if it's not then we should
        // not attempt recorrection. This is true even with a hardware keyboard connected: if the
        // view is not displayed we have no means of showing suggestions anyway, and if it is then
        // we want to show suggestions anyway.
        final SettingsValues settingsValues = mSettings.getCurrent();
        if (isInputViewShown()
                && mInputLogic.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd,
                composingSpanStart, composingSpanEnd, settingsValues)) {
            // we don't want to update a manually set shift state if selection changed towards one side
            // because this may end the manual shift, which is unwanted in case of shift + arrow keys for changing selection
            // todo: this is not fully implemented yet, and maybe should be behind a setting
            if (mKeyboardSwitcher.getKeyboard() != null && mKeyboardSwitcher.getKeyboard().mId.getElement().isAlphabetShiftedManually()
                && ((oldSelEnd == newSelEnd && oldSelStart != newSelStart) || (oldSelEnd != newSelEnd && oldSelStart == newSelStart)))
                return;
            mKeyboardSwitcher.requestUpdatingShiftState(getCurrentAutoCapsState(), getCurrentRecapitalizeState());
        }
    }

    /**
     * This is called when the user has clicked on the extracted text view,
     * when running in fullscreen mode.  The default implementation hides
     * the suggestions view when this happens, but only if the extracted text
     * editor has a vertical scroll bar because its text doesn't fit.
     * Here we override the behavior due to the possibility that a re-correction could
     * cause the suggestions strip to disappear and re-appear.
     */
    @Override
    public void onExtractedTextClicked() {
        if (mSettings.getCurrent().needsToLookupSuggestions()) {
            return;
        }

        super.onExtractedTextClicked();
    }

    /**
     * This is called when the user has performed a cursor movement in the
     * extracted text view, when it is running in fullscreen mode.  The default
     * implementation hides the suggestions view when a vertical movement
     * happens, but only if the extracted text editor has a vertical scroll bar
     * because its text doesn't fit.
     * Here we override the behavior due to the possibility that a re-correction could
     * cause the suggestions strip to disappear and re-appear.
     */
    @Override
    public void onExtractedCursorMovement(final int dx, final int dy) {
        if (mSettings.getCurrent().needsToLookupSuggestions()) {
            return;
        }

        super.onExtractedCursorMovement(dx, dy);
    }

    @Override
    public void hideWindow() {
        Log.i(TAG, "hideWindow");
        if (hasSuggestionStripView() && mSettings.getCurrent().mToolbarMode == ToolbarMode.EXPANDABLE)
            mSuggestionStripView.setToolbarVisibility(false);
        mKeyboardSwitcher.onHideWindow();

        if (TRACE) Debug.stopMethodTracing();
        if (isShowingOptionDialog()) {
            mOptionsDialog.dismiss();
            mOptionsDialog = null;
        }
        super.hideWindow();
    }

    @Override
    public void requestHideSelf(int flags) {
        super.requestHideSelf(flags);
        Log.i(TAG, "requestHideSelf: " + flags);
    }

    @Override
    public void onSwipeDownOnToolbar() {
        requestHideSelf(0);
    }

    @Override
    public void onDisplayCompletions(final CompletionInfo[] applicationSpecifiedCompletions) {
        if (DebugFlags.DEBUG_ENABLED) {
            Log.i(TAG, "Received completions:");
            if (applicationSpecifiedCompletions != null) {
                for (int i = 0; i < applicationSpecifiedCompletions.length; i++) {
                    Log.i(TAG, "  #" + i + ": " + applicationSpecifiedCompletions[i]);
                }
            }
        }
        if (!mSettings.getCurrent().mInputAttributes.mApplicationSpecifiedCompletionOn) {
            return;
        }
        // If we have an update request in flight, we need to cancel it so it does not override
        // these completions.
        mHandler.cancelUpdateSuggestionStrip();
        if (applicationSpecifiedCompletions == null) {
            setNeutralSuggestionStrip();
            return;
        }

        final ArrayList<SuggestedWords.SuggestedWordInfo> applicationSuggestedWords =
                SuggestedWords.getFromApplicationSpecifiedCompletions(
                        applicationSpecifiedCompletions);
        final SuggestedWords suggestedWords = new SuggestedWords(applicationSuggestedWords,
                null /* rawSuggestions */,
                null /* typedWord */,
                false /* typedWordValid */,
                false /* willAutoCorrect */,
                false /* isObsoleteSuggestions */,
                SuggestedWords.INPUT_STYLE_APPLICATION_SPECIFIED /* inputStyle */,
                SuggestedWords.NOT_A_SEQUENCE_NUMBER);
        // When in fullscreen mode, show completions generated by the application forcibly
        setSuggestedWords(suggestedWords);
    }

    @Override
    public void onComputeInsets(final InputMethodService.Insets outInsets) {
        super.onComputeInsets(outInsets);
        // This method may be called before {@link #setInputView(View)}.
        if (mInputView == null) {
            return;
        }
        final View visibleKeyboardView = mKeyboardSwitcher.getWrapperView();
        if (visibleKeyboardView == null) {
            return;
        }
        final int inputHeight = mInputView.getHeight();
        if (isImeSuppressedByHardwareKeyboard() && !visibleKeyboardView.isShown()) {
            // If there is a hardware keyboard and a visible software keyboard view has been hidden,
            // no visual element will be shown on the screen.
            // for some reason setting contentTopInsets and visibleTopInsets broke somewhere along the
            // way from OpenBoard to HeliBoard (GH-702, GH-1455), but not setting anything seems to work
            mInsetsUpdater.setInsets(outInsets);
            return;
        }
        final int stripHeight = mKeyboardSwitcher.isShowingStripContainer() ? mKeyboardSwitcher.getStripContainer().getHeight() : 0;
        int visibleTopY = inputHeight - visibleKeyboardView.getHeight() - stripHeight;
        if (Settings.getValues().mIsFloatingKeyboard)
            visibleTopY = getResources().getDisplayMetrics().heightPixels;

        if (hasSuggestionStripView()) {
            mSuggestionStripView.setMoreSuggestionsHeight(visibleTopY);
        }

        // Need to set expanded touchable region only if a keyboard view is being shown.
        if (visibleKeyboardView.isShown()) {
            int touchLeft = 0;
            int touchTop = mKeyboardSwitcher.isShowingPopupKeysPanel() ? 0 : visibleTopY;
            int touchRight = visibleKeyboardView.getWidth();
            int touchBottom = inputHeight + EXTENDED_TOUCHABLE_REGION_HEIGHT; // Extend touchable region below the keyboard.
            if (mSettings.getCurrent().mIsFloatingKeyboard) {
                var xy = FloatingKeyboardUtils.readPosition(this, Integer.MAX_VALUE, Integer.MAX_VALUE);
                touchLeft = xy.component1();
                touchTop = xy.component2();
                touchRight = touchLeft + mSettings.getCurrent().mFloatingWidth;
                touchBottom = touchTop + mSettings.getCurrent().mFloatingHeight + stripHeight + (int)FloatingKeyboardUtils.getFloatingHandleHeight(getResources());
            }
            outInsets.touchableInsets = InputMethodService.Insets.TOUCHABLE_INSETS_REGION;
            outInsets.touchableRegion.set(touchLeft, touchTop, touchRight, touchBottom);
        }

        // Has to be subtracted after calculating touchableRegion
        visibleTopY -= getEmojiSearchActivityHeight();

        outInsets.contentTopInsets = visibleTopY;
        outInsets.visibleTopInsets = visibleTopY;
        mInsetsUpdater.setInsets(outInsets);
    }

    public void startShowingInputView(final boolean needsToLoadKeyboard) {
        mIsExecutingStartShowingInputView = true;
        // This {@link #showWindow(boolean)} will eventually call back
        // {@link #onEvaluateInputViewShown()}.
        showWindow(true /* showInput */);
        mIsExecutingStartShowingInputView = false;
        if (needsToLoadKeyboard) {
            loadKeyboard();
        }
    }

    public void stopShowingInputView() {
        showWindow(false /* showInput */);
    }

    @Override
    public boolean onShowInputRequested(final int flags, final boolean configChange) {
        if (isImeSuppressedByHardwareKeyboard()) {
            return true;
        }
        return super.onShowInputRequested(flags, configChange);
    }

    @Override
    public boolean onEvaluateInputViewShown() {
        if (mIsExecutingStartShowingInputView) {
            return true;
        }
        return super.onEvaluateInputViewShown();
    }

    @Override
    public boolean onEvaluateFullscreenMode() {
        if (isImeSuppressedByHardwareKeyboard() || mSettings.getCurrent().mIsFloatingKeyboard) {
            // If there is a hardware keyboard or we're floating, disable full screen mode.
            return false;
        }
        // Reread resource value here, because this method is called by the framework as needed.
        final boolean isFullscreenModeAllowed = Settings.readFullscreenModeAllowed(getResources());
        if (super.onEvaluateFullscreenMode() && isFullscreenModeAllowed) {
            // TODO: Remove this hack. Actually we should not really assume NO_EXTRACT_UI
            // implies NO_FULLSCREEN. However, the framework mistakenly does.  i.e. NO_EXTRACT_UI
            // without NO_FULLSCREEN doesn't work as expected. Because of this we need this
            // hack for now.  Let's get rid of this once the framework gets fixed.
            final EditorInfo ei = getCurrentInputEditorInfo();
            if (ei == null) return false;
            final boolean noExtractUi = (ei.imeOptions & EditorInfo.IME_FLAG_NO_EXTRACT_UI) != 0;
            final boolean noFullscreen = (ei.imeOptions & EditorInfo.IME_FLAG_NO_FULLSCREEN) != 0;
            if (noExtractUi || noFullscreen) return false;
            if (mKeyboardSwitcher.getVisibleKeyboardView() == null || mSuggestionStripView == null) return false;
            final int usedHeight = mKeyboardSwitcher.getVisibleKeyboardView().getHeight() + mSuggestionStripView.getHeight();
            final int availableHeight = getResources().getDisplayMetrics().heightPixels;
            return usedHeight > availableHeight * 0.6; // if we have less than 40% available, use fullscreen mode
        }
        return false;
    }

    @Override
    public void updateFullscreenMode() {
        super.updateFullscreenMode();
        KtxKt.updateSoftInputWindowLayoutParameters(this, mInputView);
    }

    @Override
    @RequiresApi(api = Build.VERSION_CODES.R)
    public InlineSuggestionsRequest onCreateInlineSuggestionsRequest(@NonNull Bundle uiExtras) {
        Log.d(TAG,"onCreateInlineSuggestionsRequest called");
        if (Settings.getValues().mSuggestionStripHiddenPerUserSettings) {
            return null;
        }

        return InlineAutofillUtils.createInlineSuggestionRequest(mDisplayContext);
    }

    @Override
    @RequiresApi(api = Build.VERSION_CODES.R)
    public boolean onInlineSuggestionsResponse(InlineSuggestionsResponse response) {
        Log.d(TAG,"onInlineSuggestionsResponse called");
        if (Settings.getValues().mSuggestionStripHiddenPerUserSettings) {
            return false;
        }

        final List<InlineSuggestion> inlineSuggestions = response.getInlineSuggestions();
        if (inlineSuggestions.isEmpty()) {
            return false;
        }

        final View inlineSuggestionView = InlineAutofillUtils.createView(inlineSuggestions, mDisplayContext);

        // Without this function the inline autofill suggestions will not be visible
        mHandler.cancelResumeSuggestions();

        mSuggestionStripView.setExternalSuggestionView(inlineSuggestionView, true);

        return true;
    }

    public int getCurrentAutoCapsState() {
        return mInputLogic.getCurrentAutoCapsState(mSettings.getCurrent());
    }

    @Nullable
    public RecapitalizeMode getCurrentRecapitalizeState() {
        return mInputLogic.getCurrentRecapitalizeState();
    }

    /**
     * @param codePoints code points to get coordinates for.
     * @return x,y coordinates for this keyboard, as a flattened array.
     */
    public int[] getCoordinatesForCurrentKeyboard(final int[] codePoints) {
        final Keyboard keyboard = mKeyboardSwitcher.getKeyboard();
        if (null == keyboard) {
            return CoordinateUtils.newCoordinateArray(codePoints.length,
                    Constants.NOT_A_COORDINATE, Constants.NOT_A_COORDINATE);
        }
        return keyboard.getCoordinates(codePoints);
    }

    public void displaySettingsDialog() {
        launchSettings();
    }

    public boolean showInputPickerDialog() {
        if (isShowingOptionDialog()) return false;
        if (mRichImm.hasMultipleEnabledIMEsOrSubtypes(true)) {
            mOptionsDialog = InputMethodPickerKt.createInputMethodPickerDialog(this, mRichImm, mKeyboardSwitcher.getMainKeyboardView().getWindowToken());
            mOptionsDialog.show();
            return true;
        }
        return false;
    }

    private boolean isShowingOptionDialog() {
        return mOptionsDialog != null && mOptionsDialog.isShowing();
    }

    // called when language switch key is pressed (either the keyboard key, or long-press comma)
    public void switchToNextSubtype() {
        final boolean switchSubtype = mSettings.getCurrent().mLanguageSwitchKeyToOtherSubtypes;
        final boolean switchIme = mSettings.getCurrent().mLanguageSwitchKeyToOtherImes;

        // switch IME if wanted and possible
        if (switchIme && !switchSubtype && ImeCompat.INSTANCE.switchInputMethod(this))
            return;
        final boolean hasMoreThanOneSubtype = mRichImm.hasMultipleEnabledSubtypesInThisIme(true);
        // switch subtype if wanted, do nothing if no other subtype is available
        if (switchSubtype && !switchIme) {
            if (hasMoreThanOneSubtype)
                // switch to previous subtype if current one was used, otherwise cycle through list
                mSubtypeState.switchSubtype(mRichImm);
            return;
        }
        // language key set to switch both, or language key is not shown on keyboard -> switch both
        if (hasMoreThanOneSubtype && mSubtypeState.getCurrentSubtypeHasBeenUsed()) {
            mSubtypeState.switchSubtype(mRichImm);
            return;
        }
        if (ImeCompat.INSTANCE.shouldSwitchToOtherInputMethods(this)) {
            final InputMethodSubtype nextSubtype = mRichImm.getNextSubtypeInThisIme(false);
            if (nextSubtype != null) {
                switchToSubtype(nextSubtype);
                return;
            } else if (ImeCompat.INSTANCE.switchInputMethod(this)) {
                return;
            }
        }
        mSubtypeState.switchSubtype(mRichImm);
    }

    // Implementation of {@link SuggestionStripView.Listener}.
    @Override
    public void onCodeInput(final int codePoint, final int x, final int y, final boolean isKeyRepeat) {
        mKeyboardActionListener.onCodeInput(codePoint, x, y, isKeyRepeat);
    }

    // This method is public for testability of LatinIME, but also in the future it should
    // completely replace #onCodeInput.
    public void onEvent(@NonNull final Event event) {
        if (KeyCode.VOICE_INPUT == event.getKeyCode()) {
            if (!onVoiceInputKey(false)) {
                mRichImm.switchToShortcutIme(this);
            }
        } else if (KeyCode.VOICE_INPUT_LONG_FORM == event.getKeyCode()) {
            // Deliberately no fallback to switchToShortcutIme: upstream gives the voice key no
            // long-press action at all, so with this feature disabled a long-press must keep
            // doing nothing rather than start switching input methods.
            onVoiceInputKey(true);
        } else {
            // any other key ends dictation, and is then handled as normal input
            onUserInputDuringDictation("key press", event.getKeyCode() != Event.NOT_A_KEY_CODE
                    ? event.getKeyCode() : event.getCodePoint());
        }
        final InputTransaction completeInputTransaction =
                mInputLogic.onCodeInput(mSettings.getCurrent(), event,
                        mKeyboardSwitcher.getKeyboardCapsMode(),
                        mKeyboardSwitcher.getCurrentKeyboardScript(), mHandler);
        updateStateAfterInputTransaction(completeInputTransaction);
        mKeyboardSwitcher.onEvent(event, getCurrentAutoCapsState(), getCurrentRecapitalizeState());
    }

    /**
     * Handles a press of the microphone key when built-in voice input is enabled.
     *
     * @return true if dictation took over the key, false to fall through to the existing
     *         switch to another voice input method — that path stays unchanged.
     */
    private boolean onVoiceInputKey(final boolean forceLongForm) {
        final SettingsValues settingsValues = mSettings.getCurrent();
        if (!settingsValues.mUseInlineVoiceInput) return false;
        if (mVoiceInputController != null && mVoiceInputController.isActive()) {
            mVoiceInputStoppedByUser = true;
            mVoiceInputController.stop(); // the mic key toggles; it is the gesture users reach for
            return true;
        }
        final InputAttributes attributes = settingsValues.mInputAttributes;
        final VoiceSessionPolicy.Refusal refusal = VoiceSessionPolicy.INSTANCE.refusal(
                attributes.mInputType, attributes.mIsPasswordField, attributes.isMicrophoneOffByApp());
        if (refusal != null) {
            // deliberately does not fall through to the old path either: handing a password field
            // to an external voice IME is exactly what we do not want to do
            switch (refusal) {
                case PASSWORD:
                    showDictationError(R.string.voice_input_error_password,
                            R.string.voice_input_not_in_password_field, forceLongForm);
                    break;
                case APP_REQUEST:
                    showDictationError(R.string.voice_input_error_app_request,
                            R.string.voice_input_error_app_request, forceLongForm);
                    break;
                case NOT_TEXT:
                    showDictationError(R.string.voice_input_error_not_text,
                            R.string.voice_input_error_not_text, forceLongForm);
                    break;
            }
            return true;
        }
        if (!PermissionsUtil.checkAllPermissionsGranted(this, Manifest.permission.RECORD_AUDIO)) {
            // an IME cannot ask for a permission, so this is as far as we can go from here
            showDictationError(R.string.voice_input_error_keyboard_permission,
                    R.string.voice_input_no_permission, forceLongForm);
            return false;
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            showDictationError(R.string.voice_input_error_no_engine,
                    R.string.voice_input_not_available, forceLongForm);
            return false;
        }
        if (mVoiceInputController == null) {
            mVoiceInputController = new VoiceInputController(this, mVoiceInputListener);
        }
        // Settle the typing state before dictating. Otherwise a half-typed word stays in
        // WordComposer while we own a composing span, and the two disagree about what is on
        // screen. This is the same path the keyboard uses when it loses focus.
        mHandler.cancelUpdateSuggestionStrip();
        mInputLogic.finishInput();
        setNeutralSuggestionStrip();
        mVoiceInputGotResults = false;
        mVoiceInputStoppedByUser = false;
        // before start: the first ping is the one startListening plays
        if (forceLongForm && !settingsValues.mVoiceInputLongFormBeeps) mNotificationSoundMute.mute();
        mVoiceInputController.start(mRichImm.getCurrentSubtypeLocale(),
                settingsValues.mVoiceInputPreferOffline,
                // Spoken punctuation asks the engine for raw words and does the marks itself, so it
                // has to stop the engine adding its own. Measured: with formatting on, 34 of 34
                // finals carried punctuation nobody asked for and the spoken words came through as
                // well; with it off, none did and the words survived to be mapped.
                settingsValues.mVoiceInputAutoPunctuation && !settingsValues.mVoiceInputSpokenPunctuation,
                settingsValues.mVoiceInputService,
                // the plain microphone key is always short-form; long-form comes from its own
                // key or the long-press, and only when the user has made it available
                forceLongForm);
        return true;
    }

    /**
     * A labelled piece of dictated text for the log, or nothing at all unless the user has asked
     * for it. Speech is the most private thing this keyboard handles, so it stays out of the log
     * by default; the switch sits next to Save log for whoever is diagnosing wrong or repeated text.
     */
    @NonNull
    private String dictationText(@NonNull final String label, @NonNull final String text) {
        if (!mSettings.getCurrent().mVoiceInputLogText) return "";
        return ", " + label + "=[" + text + "]";
    }

    /** How far past the expected end of our text to look for it, in characters. */
    private static final int STALE_SEARCH_SLACK = 8;

    /**
     * Give up on correcting what has already been dictated, without forgetting it.
     *
     * Called when the user puts something of their own into the field mid-utterance. Dictation
     * carries on -- a spoken sentence and a typed correction in the same breath is the point of the
     * setting -- but our record of what we wrote is no longer a run of characters ending at the
     * cursor. It has a newline, a bullet or a keystroke somewhere inside it, so
     * {@link #staleInField} can no longer find where our text ends and every correction is refused.
     *
     * That refusal is not harmless. The engine ends each partial with a "." which the next partial
     * replaces, so a refused delete strands the "." and appends after it: " There's another." then
     * " There." reads as " There's another. There." on screen. And because our record still claims
     * the "." is gone, every later search in that utterance fails too. Measured on 2026-08-08: two
     * pressed keys, 17 refusals, and a line reading "There.. There's a further. indent. tab."
     *
     * Freezing draws a line instead. What is behind it is never deleted and never searched for;
     * what the engine adds after it is diffed against nothing, so it appends cleanly and the next
     * correction has a short, intact run to find.
     */
    private void freezeVoiceText() {
        if (mVoiceInputController == null || !mVoiceInputController.isActive()) return;
        if (mVoiceStreamed.length() == 0) return;
        mVoiceFrozen.append(mVoiceStreamed);
        mVoiceStreamed.setLength(0);
        mVoiceDivergenceLogged = false;
        mVoiceFrozenEndDropped = false;
    }

    /**
     * Freeze because the user is putting something of their own into the field, first taking off the
     * provisional mark the engine ended its last partial with.
     *
     * Every partial ends in "." (or "?"), which the next partial replaces if the sentence goes on.
     * Freezing mid-sentence used to keep it, and the words that followed landed after it and the
     * user's keystroke: "calcul.ations", "this can. be measured.", "each other.s methods" -- all
     * from one session on 2026-09-29. The user chose this over keeping the mark (NOTES.md, "option
     * B"), except for a Return: since 2026-10-26 a line break keeps it, see the int overload.
     *
     * Only for user input. A spoken "new line" or "outdent" freezes too, but those are dictation,
     * and the mark before them is the user's sentence end.
     */
    private void freezeVoiceTextForUserInput() {
        freezeVoiceTextForUserInput(false);
    }

    /**
     * @param deletesBehind true when the input is a Backspace, which takes the character before the
     *   cursor itself: the provisional mark is then ceded to it rather than removed first.
     */
    private void freezeVoiceTextForUserInput(final boolean deletesBehind) {
        if (!isDictating() || mVoiceStreamed.length() == 0) return;
        final boolean dropped = deletesBehind ? cedeProvisionalMark() : dropProvisionalMark();
        freezeVoiceText();
        mVoiceFrozenEndDropped = dropped;
    }

    /**
     * Backspace is about to take the last character of the field. If that is the streamed text's
     * provisional mark, it is the user's to take: the record lets go of it and nothing is deleted
     * here. Until 2026-10-25 the mark was dropped first, as for any other key, and the Backspace
     * then took the letter before it -- "I did it." became "I did i" -- so a full stop removed by
     * hand cost a letter every time (reported by the user).
     */
    private boolean cedeProvisionalMark() {
        if (!mVoiceStreamedProvisional
                || !VoiceSessionPolicy.INSTANCE.endsWithProvisionalMark(mVoiceStreamed.toString())) return false;
        final char mark = mVoiceStreamed.charAt(mVoiceStreamed.length() - 1);
        final CharSequence before = mInputLogic.mConnection.getTextBeforeCursorFromField(1);
        // the field does not end with the mark, so the Backspace takes something else
        if (before == null || before.length() != 1 || before.charAt(0) != mark) return false;
        mVoiceStreamed.setLength(mVoiceStreamed.length() - 1);
        if (DebugFlags.DEBUG_ENABLED) Log.i(TAG, "ceded the provisional '" + mark + "' to the Backspace");
        return true;
    }

    /** Remove the streamed text's provisional mark from the field, if the field still ends with it. */
    private boolean dropProvisionalMark() {
        if (!mVoiceStreamedProvisional
                || !VoiceSessionPolicy.INSTANCE.endsWithProvisionalMark(mVoiceStreamed.toString())) return false;
        final RichInputConnection connection = mInputLogic.mConnection;
        final char mark = mVoiceStreamed.charAt(mVoiceStreamed.length() - 1);
        final CharSequence before = connection.getTextBeforeCursorFromField(1);
        // the field no longer ends with our text; deleting would take something that is not ours
        if (before == null || before.length() != 1 || before.charAt(0) != mark) return false;
        mVoiceInputLastWrite = SystemClock.uptimeMillis();
        connection.deleteTextBeforeCursor(1);
        mVoiceStreamed.setLength(mVoiceStreamed.length() - 1);
        if (DebugFlags.DEBUG_ENABLED) Log.i(TAG, "dropped the provisional '" + mark + "' before freezing");
        return true;
    }

    /**
     * How much of the engine's [fullText] is behind the freeze line and must be left out of the
     * comparison, and how much of the frozen text it accounts for.
     *
     * Normally the frozen text is a prefix of what the engine is still sending, since it is the
     * beginning of the same utterance, and splitting on its length is exact. Otherwise the two are
     * lined up on their words -- see VoiceSessionPolicy.frozenCover for why marks cannot take part.
     *
     * History worth keeping: until 2026-08-16 this split on the frozen length, which stepped over the
     * space when the engine swapped a provisional "." for a comma's pause ("working.now.") and
     * compounded until whole sentences were written twice. From then until 2026-09-29 it resumed
     * where the characters stopped agreeing, which fixed that but rewrote everything after a mark
     * the engine revised behind the freeze ("could be. something useful. something useful.").
     */
    @NonNull
    private VoiceSessionPolicy.FrozenCover frozenCover(@NonNull final String fullText) {
        final int frozen = mVoiceFrozen.length();
        if (frozen == 0) return new VoiceSessionPolicy.FrozenCover(0, 0, true);
        if (startsWithFrozen(fullText)) return new VoiceSessionPolicy.FrozenCover(frozen, frozen, true);
        final VoiceSessionPolicy.FrozenCover cover =
                VoiceSessionPolicy.INSTANCE.frozenCover(mVoiceFrozen.toString(), fullText);
        // Once per freeze, not once per payload: the engine keeps resending the same utterance, so
        // a single edit would otherwise report itself twenty times over and a clean session would
        // read as a broken one.
        if (DebugFlags.DEBUG_ENABLED && !cover.getAgrees() && !mVoiceDivergenceLogged) {
            mVoiceDivergenceLogged = true;
            Log.w(TAG, "engine revised a word behind the freeze: resuming at " + cover.getEngineCovered()
                    + " of " + fullText.length() + " (this freeze, once only)"
                    + dictationText("frozen", mVoiceFrozen.toString()));
        }
        return cover;
    }

    private boolean startsWithFrozen(@NonNull final String fullText) {
        if (fullText.length() < mVoiceFrozen.length()) return false;
        for (int i = 0; i < mVoiceFrozen.length(); i++) {
            if (fullText.charAt(i) != mVoiceFrozen.charAt(i)) return false;
        }
        return true;
    }

    /**
     * How many characters at the end of the field are no longer wanted, given that everything up to
     * [agreed] of [text] should stay.
     *
     * Answered by looking at the field rather than at our own record of what was written there,
     * because the two drift: the app removes a sentence-final "." or "?" when one lands at the end
     * of a line, and after that our record is a character longer than reality. Deleting by our own
     * count would then take a character of real text with it.
     *
     * When [agreed] is zero the engine agrees with nothing we have on screen, so there is no kept
     * text to anchor on and an empty anchor would match anywhere -- it matches at once, reports
     * nothing to remove, and strands the whole run for the next append to land behind. Then the
     * only honest question is whether the field really does end with the characters we are about to
     * take back, so [stale] is what gets looked for instead.
     *
     * @return the number of characters to remove, or -1 if neither can be found, in which case
     *   nothing should be deleted — text nobody dictated is not ours to remove.
     */
    private int staleInField(@NonNull final RichInputConnection connection,
            @NonNull final String text, final int agreed, @NonNull final String stale,
            final int limit) {
        final String keep = text.substring(0, Math.min(agreed, text.length()));
        if (keep.isEmpty()) return staleAtEndOfField(connection, stale);
        final CharSequence tail = connection.getTextBeforeCursorFromField(keep.length() + limit);
        if (tail == null) {
            enterFinalsOnly("the field cannot be read");
            return -1;
        }
        final int found = VoiceSessionPolicy.INSTANCE.staleInField(tail.toString(), keep, stale, limit);
        if (found < 0) enterFinalsOnly("the field no longer ends with the dictated text");
        return found;
    }

    /**
     * The same question with nothing kept to anchor on: does the field still end with the [stale]
     * characters we mean to take back? No slack here — with no kept text on one side of them there
     * is nothing to tell a shifted match from a wrong one, so it is an exact tail or nothing.
     */
    private int staleAtEndOfField(@NonNull final RichInputConnection connection,
            @NonNull final String stale) {
        if (stale.isEmpty()) return -1;
        final CharSequence tail = connection.getTextBeforeCursorFromField(stale.length());
        if (tail == null) {
            enterFinalsOnly("the field cannot be read");
            return -1;
        }
        if (stale.contentEquals(tail)) return stale.length();
        enterFinalsOnly("the field no longer ends with the dictated text");
        return -1;
    }

    /**
     * Stop streaming into this field for the rest of the session: from here each finished utterance
     * is written once, and nothing is deleted, so nothing can be duplicated.
     *
     * Every duplicate so far was made the same way. A partial replaces the tail of the last one by
     * deleting it, and the delete is refused when the field does not end with what was written, so
     * the old tail stays and the new one lands after it: " There's another." then " There." reads
     * " There's another. There." Refusing is right -- text nobody dictated is not ours to remove --
     * but a field that refuses once will refuse again, and the only write that cannot duplicate is
     * one that never deletes. Live streaming is lost in that field only; the space bar says so.
     *
     * Reached by a field that cannot be read at all (no connection, or an app that answers null:
     * terminals, games) and by one that no longer ends with the dictated text. In the Obsidian logs
     * of 2026-09-29 and 2026-10-10, 1,400 writes, the second never happened, so a document editor
     * does not get here; the messaging apps that duplicated are where it is expected to.
     */
    private void enterFinalsOnly(@NonNull final String why) {
        if (mVoiceFinalsOnly) return;
        mVoiceFinalsOnly = true;
        Log.w(TAG, "finals only for the rest of this session: " + why);
        if (mVoiceInputUiShown) setDictationSpaceBarLabel(dictationLabel());
    }

    /** What the space bar says while a session runs. */
    @NonNull
    private String dictationLabel() {
        final boolean longForm = mVoiceInputController != null && mVoiceInputController.getLongForm();
        if (mVoiceFinalsOnly) {
            return getString(longForm ? R.string.voice_input_listening_long_form_by_phrase
                    : R.string.voice_input_listening_by_phrase);
        }
        return getString(longForm ? R.string.voice_input_listening_long_form : R.string.voice_input_listening);
    }

    private boolean containsStructural(@NonNull final String text) {
        for (int i = 0; i < text.length(); i++) {
            if (SpokenPunctuation.STRUCTURAL.indexOf(text.charAt(i)) >= 0) return true;
        }
        return false;
    }

    /** Send [times] shift-Tab, then stop correcting what they moved. */
    private void outdent(final int times) {
        if (times <= 0) return;
        for (int i = 0; i < times; i++) {
            mInputLogic.sendDownUpKeyEventWithMetaState(KeyEvent.KEYCODE_TAB, KeyEvent.META_SHIFT_ON);
        }
        freezeVoiceText();
    }

    /** Enough of the document to see past any trailing space to the character that matters. */
    private static final int SENTENCE_LOOKBACK = 8;

    /**
     * Substitute the phrases the user spoke, and — only when they are the one punctuating — take
     * back the capitals nobody asked for.
     *
     * Two halves, deliberately separated. Word substitutions like "smiley face" run whatever the
     * punctuation setting is: they stand in for a word rather than a mark, so they neither compete
     * with the engine's punctuation nor depend on its absence, and someone happy to let the engine
     * punctuate still wants them. Everything that stands in for a mark is switched with the mode.
     *
     * Capitalisation is firmly on the mode's side. Undoing the engine's capitals only makes sense
     * when the user is placing the sentence ends themselves; with automatic punctuation on, the
     * engine's capitals are the ones it means to go with its own full stops.
     *
     * Runs before anything else touches the text, so everything downstream — the diff, the freeze,
     * the tracker — sees only the transformed version and never learns this happened. That matters
     * for the freeze in particular, which compares what it froze against the engine's next payload:
     * both sides have to have been through here or neither.
     *
     * The document is read only while our own run is empty, which is the one moment the character
     * before the cursor really is what precedes this utterance. Once any of it has been written the
     * answer would be our own words. After a keystroke freezes the run the cached answer still
     * stands, because it describes where the utterance began, which has not moved.
     */
    @NonNull
    private String spokenPunctuation(@NonNull final String rawText,
            @NonNull final RichInputConnection connection) {
        final SettingsValues settingsValues = mSettings.getCurrent();
        final boolean spoken = settingsValues.mVoiceInputSpokenPunctuation;
        final boolean sentenceCaps = settingsValues.mVoiceInputSentenceCaps;
        final String substituted = SpokenPunctuation.INSTANCE.apply(rawText, spoken);
        if (!spoken && !sentenceCaps) return substituted;
        if (mVoiceStreamed.length() == 0 && mVoiceFrozen.length() == 0) {
            mVoiceAfterSentenceEnd = SpokenPunctuation.INSTANCE.endsSentence(
                    connection.getTextBeforeCursorFromField(SENTENCE_LOOKBACK));
        }
        // The dictionary is only consulted when the user has asked for capitals to come from
        // punctuation and nothing else. Without it the pass still fixes the start of an utterance,
        // which is all spoken punctuation ever needed.
        return SpokenPunctuation.INSTANCE.capitalise(substituted, mVoiceAfterSentenceEnd,
                sentenceCaps ? this::isOrdinaryWord : null);
    }

    /**
     * Whether the dictionaries know [word] as an ordinary lower-case word, and so whether a capital
     * on it came from the engine's ear rather than from meaning.
     *
     * Checks every loaded dictionary of every type — the main one, contacts, user history and the
     * personal dictionary — so a name added there is already covered, and so will a dictation
     * vocabulary be. Read-cached by the facilitator, which matters because this runs per capitalised
     * word on the streaming path.
     */
    private boolean isOrdinaryWord(@NonNull final String word) {
        return mDictionaryFacilitator.isValidSpellingWord(word);
    }

    /**
     * Put [fullText] on screen as the engine's latest word on this utterance, writing only what
     * changed.
     *
     * The engine extends rather than revises — 239 partial-to-partial transitions in one session
     * were all pure extensions — so nearly every call is an append and the text streams in as it is
     * spoken. The exception is punctuation, revised when an utterance is finalised: a spoken
     * "period" becomes "." in about one final in five. That needs the tail rewritten, so the
     * disagreeing part is deleted and reissued.
     *
     * Deliberately deleteSurroundingText and commitText rather than a composing span. A span has to
     * be replaced, and a partial can outrun the segment that finalises it, so the replacement
     * shrinks it — which Obsidian applies by keeping the discarded text, duplicating it. Backspace
     * and insert are the operations every editor has to get right.
     *
     * @param finalised true when this is the engine's last word on the utterance, so what follows
     *   it belongs to the next one and is left for the partials to stream again.
     */
    private void streamVoiceText(@NonNull final String rawText, final boolean finalised) {
        // The backstop to ending dictation on focus moving to a refused field: checked before every
        // write, not only after a focus change, because the writes worth stopping are the ones that
        // arrive by some other route -- text the engine had already queued, a session reopening.
        // Cheap: the field's details are already held here, and the result is cached per field.
        final VoiceSessionPolicy.Refusal refused = dictationRefusal(getCurrentInputEditorInfo());
        if (refused != null) {
            Log.w(TAG, "not writing dictated text into a refused field (" + refused + ")");
            cancelVoiceInput("refused field at write");
            return;
        }
        // the app is between fields; this is written when the keyboard is back, or not at all
        if (mVoiceHidden) {
            holdVoiceText(rawText, finalised);
            return;
        }
        // A field on finals only shows nothing of an utterance until it is finished. The one
        // exception is the utterance that was mid-stream when the switch happened: its words are on
        // screen and its final still has to settle them.
        if (mVoiceFinalsOnly && !finalised && mVoiceStreamed.length() == 0) return;
        final RichInputConnection connection = mInputLogic.mConnection;
        final String fullText = spokenPunctuation(rawText, connection);
        // Everything the user has typed behind is off limits, so only the part of the utterance
        // dictated since then takes part in this. The engine keeps resending the whole utterance,
        // which is why the frozen part has to be subtracted rather than forgotten.
        String frozenBefore = mVoiceFrozen.toString();
        VoiceSessionPolicy.FrozenCover cover = frozenCover(fullText);
        String text = fullText.substring(cover.getEngineCovered());
        // after a dropped provisional mark, a mark here would land after the user's keystroke
        if (mVoiceFrozenEndDropped && cover.getAgrees() && cover.getFrozenUsed() == frozenBefore.length())
            text = VoiceSessionPolicy.INSTANCE.dropLeadingMarks(text);
        // At the start of a line -- after a pressed Return or Tab, a spoken "new line" or "indent",
        // or at the top of an empty field -- the space the engine puts in front of a segment would
        // indent the line by one character (reported by the user, 2026-10-25). The space goes before
        // the line break instead; see spaceBeforeLineBreak. Decided once per utterance, while nothing
        // of it is on screen, and held until its final: a final gains a leading space its partials
        // lacked, so judging each payload by itself would put the space back on the final. Not held
        // past it -- until 2026-10-26 it was, and the overshoot kept the run going, so every sentence
        // after a line start lost its space: "talking.Long form".
        if (mVoiceStreamed.length() == 0) {
            mVoiceAtLineStart = VoiceSessionPolicy.INSTANCE.noSpaceWanted(
                    connection.getTextBeforeCursorFromField(1));
        }
        // A mark there too: after a Send emptied the field mid-utterance, the engine's comma for the
        // words that went with the message would open the next one.
        if (mVoiceAtLineStart) text = VoiceSessionPolicy.INSTANCE.startOfLine(text);
        String onScreen = mVoiceStreamed.toString();
        int agreed = VoiceSessionPolicy.INSTANCE.agreedPrefixLength(onScreen, text);
        // Not onScreen.length() - agreed: on a final, what lies past the engine's text is the next
        // utterance the partials have already streamed, not something to take back. See
        // VoiceSessionPolicy.staleLength.
        // On finals only, a final takes back everything past agreement, the overshoot included: the
        // next utterance's partials are not going to extend those words, so its final writes them
        // again, once, and they must not be there twice.
        int stale = VoiceSessionPolicy.INSTANCE.staleLength(onScreen, text, finalised && !mVoiceFinalsOnly);
        // Deleting is the one thing here that could eat text we did not write, so it only happens
        // when the field still ends with exactly what we put there. A stray keystroke or a cursor
        // move makes that false; then nothing is removed and this becomes a plain append.
        if (stale > 0) {
            // How much to remove is derived from the field, not from our own record of it. The app
            // deletes a sentence-final "." or "?" of its own accord when one lands at the end of a
            // line -- seen eight times in one session, never after a letter -- and from then on the
            // two disagree by a character. Trusting our record either removes the wrong character or
            // refuses and leaves the stale words on screen.
            final int inField = staleInField(connection, text, agreed,
                    onScreen.substring(Math.min(agreed, onScreen.length())),
                    stale + STALE_SEARCH_SLACK);
            if (inField < 0) {
                // The field changed under the utterance: the app sent or cleared the message, or the
                // user moved the cursor. Appending past agreement here, as until 2026-11-28, kept the
                // stale tail on screen AND wrote its revision after it -- "switch state. statement."
                // -- and every later partial of the utterance did the same, a mark and a repeated
                // word at a time. Instead what is on screen becomes frozen, never deleted or searched
                // for, and only words the engine adds beyond it are written.
                Log.i(TAG, "not deleting: cannot find where our text ends in the field; freezing it"
                        + dictationText("keeping", text.substring(0, agreed)));
                freezeVoiceText();
                frozenBefore = mVoiceFrozen.toString();
                cover = frozenCover(fullText);
                text = fullText.substring(cover.getEngineCovered());
                // An emptied field (a sent message) is a line start: no leading space, and no mark
                // revised onto the end of words that have already gone.
                mVoiceAtLineStart = VoiceSessionPolicy.INSTANCE.noSpaceWanted(
                        connection.getTextBeforeCursorFromField(1));
                if (mVoiceAtLineStart) text = VoiceSessionPolicy.INSTANCE.startOfLine(text);
                onScreen = "";
                agreed = 0;
                stale = 0;
            } else {
                stale = inField;
            }
        }
        final String addition = text.substring(Math.min(agreed, text.length()));
        if (DebugFlags.DEBUG_ENABLED) {
            Log.i(TAG, (finalised ? "voice final: " : "voice partial: ") + "agreed=" + agreed
                    + ", removing=" + stale + ", adding=" + addition.length()
                    + ", frozen=" + mVoiceFrozen.length()
                    + dictationText("engine", text) + dictationText("onScreen", onScreen));
        }
        // A no-op write still has to fall through: the bookkeeping below is what tells the next
        // utterance where it starts, and skipping it leaves the tracker describing an utterance
        // that has already been finalised.
        if (stale > 0 || !addition.isEmpty()) {
            mVoiceInputLastWrite = SystemClock.uptimeMillis();
            connection.beginBatchEdit();
            if (stale > 0) connection.deleteTextBeforeCursor(stale);
            if (!addition.isEmpty()) connection.commitText(addition, 1);
            connection.endBatchEdit();
            forgetLastTypedWord();
        }
        // A spoken line break or indent is answered by the app with a bullet and an indent of its
        // own, put behind text this is still tracking -- the same thing a pressed Return does, and
        // it gets the same answer. Without this the run has a hole in it and every correction after
        // it is refused, which is what a whole line reading "There.. There's a further. indent. tab."
        // was made of.
        if (containsStructural(addition)) freezeVoiceText();

        if (!finalised) {
            mVoiceStreamed.setLength(0);
            mVoiceStreamed.append(text);
            mVoiceStreamedProvisional = true;
            return;
        }
        // Past the end of the finalised utterance the engine has already sent words that belong to
        // the next one. They stay on screen and stay tracked, so the partials that follow extend
        // them instead of writing them a second time. Reachable because staleLength leaves them
        // alone; when something really was revised, stale covers them and there is nothing to keep.
        final String overshoot = !mVoiceFinalsOnly && stale == 0 && onScreen.length() > text.length()
                ? onScreen.substring(text.length()) : "";
        mVoiceStreamed.setLength(0);
        mVoiceStreamed.append(overshoot);
        // the overshoot is partial text, so its last mark is still the engine's guess
        mVoiceStreamedProvisional = !overshoot.isEmpty();
        // The next utterance follows this one's words, so it is not at a line start -- unless this
        // final added no words: everything was behind a freeze, and the overshoot begins where this
        // utterance would have, at the line start already decided. Seen 2026-10-26 after a Return:
        // clearing it there put the space back on " Okay, we've done that".
        if (!text.isEmpty()) mVoiceAtLineStart = false;
        // Unindenting is a key event, not a character, so it cannot be streamed into place with the
        // words and happens here instead -- once, for a finalised utterance. Partials repeat the
        // whole utterance, so acting on those would walk the text left across the screen.
        if (mSettings.getCurrent().mVoiceInputSpokenPunctuation)
            outdent(SpokenPunctuation.INSTANCE.outdents(rawText));
        // The next utterance is a fresh string from the engine, so nothing of this one is still in
        // front of it to subtract -- except frozen words the partials ran into past this final's
        // end. Those belong to the next utterance, which will send them again, so they stay as its
        // freeze line and are not written twice.
        final String carry = VoiceSessionPolicy.INSTANCE.frozenCarryAfterFinal(frozenBefore, cover);
        mVoiceFrozen.setLength(0);
        mVoiceFrozen.append(carry);
        mVoiceDivergenceLogged = false;
        // the carry ends where the frozen text did, so a dropped mark there is still dropped
        if (carry.isEmpty()) mVoiceFrozenEndDropped = false;
        if (DebugFlags.DEBUG_ENABLED && !carry.isEmpty()) {
            Log.i(TAG, "carrying " + carry.length() + " frozen characters into the next utterance"
                    + dictationText("carry", carry));
        }
        if (DebugFlags.DEBUG_ENABLED && mSettings.getCurrent().mVoiceInputLogText) {
            final CharSequence actual = connection.getTextBeforeCursorFromField(140);
            Log.i(TAG, "field now ends" + dictationText("actual", actual == null ? "<null>" : actual.toString()));
        }
    }

    /**
     * Dictated text now stands between the cursor and the last word typed, so Backspace must not
     * try to revert that word's autocorrection. It did: the revert deletes by the typed word's
     * length, and found dictated text there -- a crash with debug mode on (2026-10-27, "we thought
     * we were reverting "that", but before the cursor we found " app"") and, with it off, dictated
     * characters silently swapped for the typed word.
     */
    private void forgetLastTypedWord() {
        mInputLogic.mLastComposedWord = LastComposedWord.NOT_A_COMPOSED_WORD;
    }

    /** Whether a dictation session is running, whatever the recognizer is doing this instant. */
    boolean isDictating() {
        return mVoiceInputController != null && mVoiceInputController.isActive();
    }

    /**
     * Whether typing, gestures and cursor moves should leave dictation running. Long form only.
     *
     * Short form is one thought spoken into a field, and the user's decision of 2026-09-29 is that
     * it behaves the way every other keyboard's microphone does: touch a key, move the cursor or
     * leave the field and it stops. Long form keeps the setting, since composing prose is where a
     * spoken sentence and a typed correction in the same breath is actually wanted.
     */
    private boolean keepsTypingDuringDictation() {
        return mSettings.getCurrent().mVoiceInputKeepTyping
                && isDictating() && mVoiceInputController.getLongForm();
    }

    /**
     * The user is putting something of their own into the field while a session may be running.
     *
     * @param code the key code, or the code point typed when there is none; NOT_A_KEY_CODE when
     *             the input is not a single key (a gesture, a multi-character string)
     */
    private void onUserInputDuringDictation(final String reason, final int code) {
        clearDictationError(); // any input means the message has been seen, or is not wanted
        if (!isDictating()) return;
        if (keepsTypingDuringDictation()) {
            // dictation continues; stop correcting what the input is about to land behind
            freezeVoiceTextForUserInput(code);
        } else if (shortFormIgnoresKey(code)) {
            freezeVoiceTextForUserInput(code);
            // The key moves the cursor itself -- an indent, a space, an arrow -- and that move has
            // to read as expected, or onUpdateSelection ends the session the key was meant to spare.
            mVoiceInputLastWrite = SystemClock.uptimeMillis();
            Log.i(TAG, "short-form dictation continues through key " + code);
        } else {
            cancelVoiceInput(reason);
        }
    }

    /**
     * Freeze for a key that dictation carries on through. A line break keeps the engine's
     * provisional mark, since a Return is where a sentence ends: dropping it, as every other key
     * does, cost the line its full stop (the user's call, 2026-10-26, reversing option B for Return
     * only). Then the separating space goes in ahead of the break.
     */
    private void freezeVoiceTextForUserInput(final int code) {
        if (!insertsLineBreak(code)) {
            freezeVoiceTextForUserInput(code == KeyCode.DELETE);
            return;
        }
        freezeVoiceText();
        spaceBeforeLineBreak();
    }

    /** Whether the key makes a line break, rather than sending or searching with an Enter. */
    private boolean insertsLineBreak(final int code) {
        return code == KeyCode.SHIFT_ENTER || (code == Constants.CODE_ENTER
                && InputTypeUtils.getImeOptionsActionIdFromEditorInfo(getCurrentInputEditorInfo())
                        == EditorInfo.IME_ACTION_NONE);
    }

    /**
     * A Return pressed while dictation carries on: put the space that separates sentences at the end
     * of the line it closes, since the next segment's leading space is dropped at the start of the
     * new one. The user's choice, 2026-10-26: "here. \nOkay" rather than "here.\n Okay". A spoken
     * "new line" gets the same from SpokenPunctuation.
     *
     * Only for a Return that makes a line break -- one that sends or searches would carry the space
     * off with the message -- and only after something that is not already whitespace.
     */
    private void spaceBeforeLineBreak() {
        final RichInputConnection connection = mInputLogic.mConnection;
        final CharSequence before = connection.getTextBeforeCursorFromField(1);
        if (before == null || before.length() == 0 || Character.isWhitespace(before.charAt(0))) return;
        mVoiceInputLastWrite = SystemClock.uptimeMillis();
        connection.commitText(" ", 1);
    }

    /** Whether the user has let the plain microphone key's dictation carry on through this key. */
    private boolean shortFormIgnoresKey(final int code) {
        if (code == Event.NOT_A_KEY_CODE || mVoiceInputController.getLongForm()) return false;
        final SettingsValues settingsValues = mSettings.getCurrent();
        return VoiceSessionPolicy.INSTANCE.shortFormIgnoresKey(code,
                settingsValues.mVoiceInputShortFormKeepOnTab, settingsValues.mVoiceInputShortFormIgnoredKeys);
    }

    @Nullable private EditorInfo mRefusalCheckedFor;
    @Nullable private VoiceSessionPolicy.Refusal mRefusalForChecked;
    private int mRefusalCheckedType;

    /** Whether built-in dictation refuses this field, and why; null when it may be dictated into. */
    @Nullable
    private VoiceSessionPolicy.Refusal dictationRefusal(@Nullable final EditorInfo editorInfo) {
        if (editorInfo == null) return null;
        // keyed on the type too, in case a framework ever reuses the object for another field
        if (editorInfo != mRefusalCheckedFor || editorInfo.inputType != mRefusalCheckedType) {
            final InputAttributes attributes = new InputAttributes(editorInfo, isFullscreenMode(), getPackageName());
            mRefusalForChecked = VoiceSessionPolicy.INSTANCE.refusal(attributes.mInputType,
                    attributes.mIsPasswordField, attributes.isMicrophoneOffByApp());
            mRefusalCheckedFor = editorInfo;
            mRefusalCheckedType = editorInfo.inputType;
        }
        return mRefusalForChecked;
    }

    private void cancelVoiceInput(final String reason) {
        if (mVoiceInputController != null && mVoiceInputController.isActive()) {
            Log.i(TAG, "cancelling voice input: " + reason);
            mVoiceInputController.cancel();
        }
    }

    private void showVoiceInputToast(final int resId) {
        Toast.makeText(this, resId, Toast.LENGTH_LONG).show();
    }

    /**
     * Say why dictation failed where the user is looking: [labelResId] on the space bar and the
     * voice key tinted, for {@link #DICTATION_ERROR_MILLIS} or until the next key. The toast,
     * [toastResId], is only for when no keyboard is on screen to carry the message.
     */
    private void showDictationError(final int labelResId, final int toastResId, final boolean longForm) {
        final MainKeyboardView view = mKeyboardSwitcher.getMainKeyboardView();
        if (view == null || !view.isShown()) {
            showVoiceInputToast(toastResId);
            return;
        }
        // Posted, because an engine error arrives just before the session's own teardown, which
        // clears the space bar label and the key in the same call and would wipe this straight away.
        mHandler.post(() -> {
            mHandler.removeCallbacks(mClearDictationError);
            mDictationErrorShown = true;
            setDictationSpaceBarLabel(getString(labelResId));
            if (hasSuggestionStripView()) mSuggestionStripView.setVoiceInputError(longForm);
            mHandler.postDelayed(mClearDictationError, DICTATION_ERROR_MILLIS);
        });
    }

    private void clearDictationError() {
        mHandler.removeCallbacks(mClearDictationError);
        if (!mDictationErrorShown) return;
        mDictationErrorShown = false;
        if (mVoiceInputUiShown) return; // a new session has the space bar and the key now
        setDictationSpaceBarLabel(null);
        if (hasSuggestionStripView()) mSuggestionStripView.setVoiceInputActive(false);
    }

    // Dictated text is written straight to the input connection and never through InputLogic, so
    // it is not composed, not autocorrected and not learned. That last part also satisfies
    // IME_FLAG_NO_PERSONALIZED_LEARNING for free.
    private final VoiceInputController.Listener mVoiceInputListener = new VoiceInputController.Listener() {
        @Override
        public void onVoiceInputStarted() {
            Log.i(TAG, "voice input started");
            mVoiceStreamed.setLength(0);
            mVoiceFrozen.setLength(0);
            mVoiceStreamedProvisional = false;
            mVoiceFrozenEndDropped = false;
            // a fresh session gets a fresh chance at streaming, whatever the last one found
            mVoiceFinalsOnly = false;
            mVoiceAtLineStart = false;
            final EditorInfo editorInfo = getCurrentInputEditorInfo();
            mVoiceField = editorInfo == null ? null : VoiceSessionPolicy.FieldIdentity.Companion.of(editorInfo);
            keepScreenOn(true);
            showDictationUi();
        }

        @Override
        public void onVoiceInputListening() {
            // A session that has been reopened sends its text from the beginning, so what the last
            // one streamed is no longer anything to reconcile against. It stays on screen and the
            // new utterance is appended after it.
            //
            // Left in place it would be worse than useless: the first partial of the new session
            // disagrees with it from the first character, so it is read as stale and deleted --
            // words the user spoke, removed for having been caught by a session that has ended.
            // Reachable whenever a silence ends the session while the partials had run past the
            // last final, which is the ordinary way of trailing off mid-sentence.
            mVoiceStreamed.setLength(0);
            mVoiceFrozen.setLength(0);
            mVoiceStreamedProvisional = false;
            mVoiceFrozenEndDropped = false;
        }

        @Override
        public void onVoiceInputPartial(@NonNull final String text) {
            // Streamed into the field as it arrives, a few words at a time. Safe because the engine
            // does not take words back — only punctuation is revised, and only when an utterance is
            // finalised, which onVoiceInputFinal repairs. Never a composing span: replacing one is
            // what duplicated text, since a partial can outrun the segment that finalises it.
            streamVoiceText(text, false);
        }

        @Override
        public void onVoiceInputFinal(@NonNull final String text) {
            mVoiceInputGotResults = true;
            streamVoiceText(text, true);
        }

        @Override
        public void onVoiceInputRms(final float rmsDb) {
            if (DebugFlags.DEBUG_ENABLED) {
                // a flat value here means no audio is reaching the recognizer
                Log.i(TAG, "voice rms: " + rmsDb);
            }
            // COMMENTED OUT, not deleted: the dictation row's microphone dimmed and brightened with
            // this, which was the only thing on screen saying the keyboard could hear anything. The
            // pinned voice key does not react to level — it shows that a session is running, not
            // that sound is arriving. Nothing else consumes rms now; the log line above is the
            // instrument if a session ever goes silent again.
            // if (mVoiceInputStrip != null) {
            //     mVoiceInputStrip.onRms(rmsDb);
            // }
        }

        @Override
        public void onVoiceInputError(final int error) {
            Log.w(TAG, "voice error: " + VoiceInputController.Companion.errorName(error));
            // Only the errors that mean "this cannot work as configured" are worth interrupting
            // the user for; no match and speech timeout are ordinary and the session restarts on
            // them. But a fallback must never be a silent no-op.
            final boolean longForm = mVoiceInputController != null && mVoiceInputController.getLongForm();
            switch (error) {
                case SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS:
                    // The keyboard's own grant was checked before starting, so this is the engine
                    // being refused -- Claude's, recording in the background, on 2026-10-02.
                    showDictationError(R.string.voice_input_error_engine_permission,
                            R.string.voice_input_no_permission, longForm);
                    break;
                case SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE:
                case SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED:
                    showDictationError(R.string.voice_input_error_language,
                            R.string.voice_input_language_unavailable, longForm);
                    break;
                case SpeechRecognizer.ERROR_CLIENT:
                    showDictationError(R.string.voice_input_error_no_engine,
                            R.string.voice_input_not_available, longForm);
                    break;
                case SpeechRecognizer.ERROR_NO_MATCH:
                case SpeechRecognizer.ERROR_SPEECH_TIMEOUT:
                    // Ordinary between sentences, and the session restarts on it — but if the
                    // whole session produced nothing, the user just watched a microphone open,
                    // listen and do nothing. That is indistinguishable from a broken keyboard, and
                    // it is what a wedged recognition engine actually looks like.
                    if (!mVoiceInputGotResults && !mVoiceInputStoppedByUser)
                        showDictationError(R.string.voice_input_error_no_speech,
                                R.string.voice_input_no_speech, longForm);
                    break;
                default:
                    break;
            }
        }

        @Override
        public void onVoiceInputEngineWedged(final boolean recovering) {
            if (!recovering) {
                // the session really is over, and the keyboard going quiet with no explanation is
                // exactly what a bug in this feature looks like from the outside
                showDictationError(R.string.voice_input_error_engine_stopped,
                        R.string.voice_input_engine_stopped,
                        mVoiceInputController != null && mVoiceInputController.getLongForm());
                return;
            }
            Log.w(TAG, "speech engine stopped listening, rebuilding it");
            // Deliberately not a toast. Dictation is still running, so anything that overlays the
            // keyboard or steals attention would interrupt the thing it is reporting on. The space
            // bar is already where this session says what it is doing, and it clears itself: the
            // rebuilt session sets the label back to "Listening…"/"Dictation" a moment later.
            // Only while the session is on screen, since that is what clears the label at the end.
            if (mVoiceInputUiShown) {
                setDictationSpaceBarLabel(getString(R.string.voice_input_reconnecting));
            }
        }

        @Override
        public void onVoiceInputStopped() {
            Log.i(TAG, "voice input stopped");
            mHandler.removeCallbacks(mVoiceHiddenExpiry);
            mVoiceHidden = false;
            mVoiceHeld.clear();
            mVoiceField = null;
            mNotificationSoundMute.restore();
            keepScreenOn(false);
            hideDictationUi();
        }
    };

    /**
     * Hold the screen on while a session runs. Speech is not a touch, so the screen timeout counts
     * down through dictation, and when it fires the lock screen takes the keyboard away and the
     * hidden-keyboard grace ends the session (reported 2026-10-26, confirmed against the phone's
     * screen_toggled events: off by timeout under a second after each "keyboard gone").
     *
     * A window flag rather than a wake lock: it lapses by itself whenever the keyboard is not on
     * screen, needs no permission, and a deliberate press of the power button still ends things.
     */
    private void keepScreenOn(final boolean on) {
        final Window window = getWindow().getWindow();
        if (window == null) return;
        if (on) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    /**
     * Show that a session is running: the pinned voice key takes the highlight, and the space bar
     * says what kind of session it is. Both are places the user is already looking, and the key is
     * also how they stop — it toggles.
     *
     * There is deliberately no row of its own. {@link VoiceInputStrip} built one, kept in case it is
     * wanted again, but a control whose only job is stopping the session duplicates a key that
     * already does that, in the space the toolbar keys need.
     */
    private void showDictationUi() {
        if (!hasSuggestionStripView()) return;
        clearDictationError();
        final boolean longForm = mVoiceInputController != null && mVoiceInputController.getLongForm();
        mVoiceInputUiShown = true;
        // COMMENTED OUT, not deleted: the dictation row. See VoiceInputStrip.
        // mVoiceInputStrip = VoiceInputStrip.Companion.create(this, mSuggestionStripView, () -> {
        //     if (mVoiceInputController != null) mVoiceInputController.stop();
        //     return Unit.INSTANCE;
        // });
        // mSuggestionStripView.setExternalSuggestionView(mVoiceInputStrip.getRoot(), false);
        mSuggestionStripView.setVoiceInputActive(true, longForm);
        setDictationSpaceBarLabel(dictationLabel());
        // The toolbar is expanded, since the mic key lives there, and an expanded toolbar hides the
        // pinned keys — including the voice key showing the session and offering the way out of it.
        //
        // Only when there is such a key to uncover. Nothing is pinned by default, and closing the
        // toolbar then takes away the microphone the user just pressed without putting anything in
        // its place: the session would run with only the space bar label to show for it.
        if (mSuggestionStripView.hasPinnedVoiceKey(longForm)) {
            mSuggestionStripView.setToolbarVisibility(false);
        }
    }

    private void hideDictationUi() {
        if (!mVoiceInputUiShown) return;
        mVoiceInputUiShown = false;
        if (hasSuggestionStripView()) {
            mSuggestionStripView.setVoiceInputActive(false);
            setNeutralSuggestionStrip();
        }
        setDictationSpaceBarLabel(null);
    }

    /** The space bar says "Listening…" while dictating; it is empty space the user is not using. */
    private void setDictationSpaceBarLabel(@Nullable final String label) {
        final MainKeyboardView view = mKeyboardSwitcher.getMainKeyboardView();
        if (view != null) view.setDictationLabel(label);
    }

    public void onTextInput(@Nullable String rawText) {
        if (rawText == null) return;
        // Keys that emit a whole string do not come through onEvent, so this is their only chance
        // to end short-form dictation, or draw the freeze line before the text lands behind our
        // dictated run.
        onUserInputDuringDictation("text key", rawText.codePointCount(0, rawText.length()) == 1
                ? rawText.codePointAt(0) : Event.NOT_A_KEY_CODE);
        // TODO: have the keyboard pass the correct key code when we need it.
        Event event = Event.createSoftwareTextEvent(rawText, KeyCode.MULTIPLE_CODE_POINTS, null);
        InputTransaction completeInputTransaction = mInputLogic.onTextInput(mSettings.getCurrent(),
            event, mKeyboardSwitcher.getKeyboardCapsMode(), mHandler);
        updateStateAfterInputTransaction(completeInputTransaction);
        mInputLogic.restartSuggestionsOnWordTouchedByCursor(mSettings.getCurrent(), mKeyboardSwitcher.getCurrentKeyboardScript());
        mKeyboardSwitcher.onEvent(event, getCurrentAutoCapsState(), getCurrentRecapitalizeState());
    }

    public void onStartBatchInput() {
        // Gesture typing does not go through onEvent, so the any-key-cancels rule there does not
        // cover it. Without this, dictation could keep running while a gesture is committed and
        // the two would interleave text in the same field.
        onUserInputDuringDictation("gesture typing", Event.NOT_A_KEY_CODE);
        mInputLogic.onStartBatchInput(mSettings.getCurrent(), mKeyboardSwitcher, mHandler);
        mGestureConsumer.onGestureStarted(mRichImm.getCurrentSubtypeLocale(), mKeyboardSwitcher.getKeyboard());
    }

    public void onUpdateBatchInput(final InputPointers batchPointers) {
        mInputLogic.onUpdateBatchInput(batchPointers);
    }

    public void onEndBatchInput(final InputPointers batchPointers) {
        mInputLogic.onEndBatchInput(batchPointers);
        mGestureConsumer.onGestureCompleted(batchPointers);
    }

    public void onCancelBatchInput() {
        mInputLogic.onCancelBatchInput(mHandler);
        mGestureConsumer.onGestureCanceled();
    }

    /**
     * To be called after the InputLogic has gotten a chance to act on the suggested words by the
     * IME for the full gesture, possibly updating the TextView to reflect the first suggestion.
     * <p>
     * This method must be run on the UI Thread.
     * @param suggestedWords suggested words by the IME for the full gesture.
     */
    public void onTailBatchInputResultShown(final SuggestedWords suggestedWords) {
        mGestureConsumer.onImeSuggestionsProcessed(suggestedWords,
                mInputLogic.getComposingStart(), mInputLogic.getComposingLength(),
                mDictionaryFacilitator);
    }

    // This method must run on the UI Thread.
    private void showGesturePreviewAndSetSuggestions(@NonNull final SuggestedWords suggestedWords,
                                              final boolean dismissGestureFloatingPreviewText) {
        setSuggestions(suggestedWords);
        final MainKeyboardView mainKeyboardView = mKeyboardSwitcher.getMainKeyboardView();
        mainKeyboardView.showGestureFloatingPreviewText(suggestedWords,
                dismissGestureFloatingPreviewText /* dismissDelayed */);
    }

    public boolean hasSuggestionStripView() {
        return null != mSuggestionStripView;
    }

    private void setSuggestedWords(final SuggestedWords suggestedWords) {
        final SettingsValues currentSettingsValues = mSettings.getCurrent();
        mInputLogic.setSuggestedWords(suggestedWords);
        // TODO: Modify this when we support suggestions with hard keyboard
        if (!hasSuggestionStripView()) {
            return;
        }
        if (!onEvaluateInputViewShown()) {
            return;
        }

        final boolean isEmptyApplicationSpecifiedCompletions =
                currentSettingsValues.mInputAttributes.mApplicationSpecifiedCompletionOn
                        && suggestedWords.isEmpty();
        final boolean noSuggestionsFromDictionaries = suggestedWords.isEmpty()
                || suggestedWords.isPunctuationSuggestions()
                || isEmptyApplicationSpecifiedCompletions;

        if (currentSettingsValues.mSuggestionsEnabled
                || currentSettingsValues.mInputAttributes.mApplicationSpecifiedCompletionOn
                // We should clear the contextual strip if there is no suggestion from dictionaries.
                || noSuggestionsFromDictionaries) {
            mSuggestionStripView.setSuggestions(suggestedWords,
                    mRichImm.getCurrentSubtype().isRtlSubtype());
            // Auto hide the toolbar if dictionary suggestions are available
            if (currentSettingsValues.mAutoHideToolbar && !noSuggestionsFromDictionaries) {
                mSuggestionStripView.setToolbarVisibility(false);
            }
        }
    }

    @Override
    public void setSuggestions(final SuggestedWords suggestedWords) {
        if (suggestedWords.isEmpty()) {
            // avoids showing clipboard suggestion when starting gesture typing
            // should be fine, as there will be another suggestion in a few ms
            // (but not a great style to avoid this visual glitch, maybe revert this commit and replace with sth better)
            if (suggestedWords.mInputStyle != SuggestedWords.INPUT_STYLE_UPDATE_BATCH)
                setNeutralSuggestionStrip();
        } else {
            setSuggestedWords(suggestedWords);
        }
        // Cache the auto-correction in accessibility code so we can speak it if the user
        // touches a key that will insert it.
        AccessibilityUtils.Companion.getInstance().setAutoCorrection(suggestedWords);
    }

    @Override
    public void showSuggestionStrip() {
        if (hasSuggestionStripView()) {
            mSuggestionStripView.setToolbarVisibility(false);
        }
    }

    // Called from {@link SuggestionStripView} through the {@link SuggestionStripView#Listener}
    // interface
    @Override
    public void pickSuggestionManually(final SuggestedWordInfo suggestionInfo) {
        // The user is about to change text of their own accord, which is the same thing a keystroke
        // does: what dictation has already written stops being ours to correct.
        freezeVoiceTextForUserInput();
        final InputTransaction completeInputTransaction = mInputLogic.onPickSuggestionManually(
                mSettings.getCurrent(), suggestionInfo,
                mKeyboardSwitcher.getKeyboardCapsMode(),
                mKeyboardSwitcher.getCurrentKeyboardScript(),
                mHandler);
        updateStateAfterInputTransaction(completeInputTransaction);
    }

    /**
     *  Checks if a recent clipboard suggestion is available. If available, it is set in suggestion strip.
     *  returns whether a clipboard suggestion has been set.
     */
    public boolean tryShowClipboardSuggestion() {
        final View clipboardView = mClipboardHistoryManager.getClipboardSuggestionView(getCurrentInputEditorInfo(), mSuggestionStripView);
        if (clipboardView != null && hasSuggestionStripView()) {
            mSuggestionStripView.setExternalSuggestionView(clipboardView, false);
            return true;
        }
        return false;
    }

    // This will first try showing a clipboard suggestion. On success, the toolbar will be hidden
    // if the "Auto hide toolbar" is enabled. Otherwise, an empty suggestion strip (if prediction
    // is enabled) or punctuation suggestions (if it's disabled) will be set.
    // Then, the toolbar will be shown automatically if the relevant setting is enabled
    // and there is a selection of text or it's the start of a line.
    @Override
    public void setNeutralSuggestionStrip() {
        final SettingsValues currentSettings = mSettings.getCurrent();
        if (tryShowClipboardSuggestion()) {
            // clipboard suggestion has been set
            if (hasSuggestionStripView() && currentSettings.mAutoHideToolbar)
                mSuggestionStripView.setToolbarVisibility(false);
            return;
        }
        final SuggestedWords neutralSuggestions = currentSettings.mSuggestPunctuation
                ? currentSettings.mPunctuationSuggestions
                : SuggestedWords.getEmptyInstance();
        setSuggestedWords(neutralSuggestions);
        if (hasSuggestionStripView() && currentSettings.mAutoShowToolbar) {
            final int codePointBeforeCursor = mInputLogic.mConnection.getCodePointBeforeCursor();
            if (mInputLogic.mConnection.hasSelection()
                    || codePointBeforeCursor == Constants.NOT_A_CODE
                    || codePointBeforeCursor == Constants.CODE_ENTER) {
                mSuggestionStripView.setToolbarVisibility(true);
            }
        }
    }

    @Override
    public void removeSuggestion(final String word) {
        mDictionaryFacilitator.removeWord(word);
    }

    @Override
    public void removeExternalSuggestions() {
        setNeutralSuggestionStrip();
        mHandler.postResumeSuggestions(false);
    }

    private void loadKeyboard() {
        // Since we are switching languages, the most urgent thing is to let the keyboard graphics
        // update. LoadKeyboard does that, but we need to wait for buffer flip for it to be on
        // the screen. Anything we do right now will delay this, so wait until the next frame
        // before we do the rest, like reopening dictionaries and updating suggestions. So we
        // post a message.
        mHandler.postReopenDictionaries();
        loadSettings();
        if (mKeyboardSwitcher.getMainKeyboardView() != null) {
            // Reload keyboard because the current language has been changed.
            mKeyboardSwitcher.reloadMainKeyboard();
        }
    }

    /**
     * After an input transaction has been executed, some state must be updated. This includes
     * the shift state of the keyboard and suggestions. This method looks at the finished
     * inputTransaction to find out what is necessary and updates the state accordingly.
     * @param inputTransaction The transaction that has been executed.
     */
    private void updateStateAfterInputTransaction(final InputTransaction inputTransaction) {
        switch (inputTransaction.getRequiredShiftUpdate()) {
            case InputTransaction.SHIFT_UPDATE_LATER -> mHandler.postUpdateShiftState();
            case InputTransaction.SHIFT_UPDATE_NOW -> mKeyboardSwitcher
                    .requestUpdatingShiftState(getCurrentAutoCapsState(), getCurrentRecapitalizeState());
            default -> {
            } // SHIFT_NO_UPDATE
        }
        if (inputTransaction.requiresUpdateSuggestions()) {
            final int inputStyle;
            if (inputTransaction.getEvent().isSuggestionStripPress()) {
                // Suggestion strip press: no input.
                inputStyle = SuggestedWords.INPUT_STYLE_NONE;
            } else if (inputTransaction.getEvent().isGesture()) {
                inputStyle = SuggestedWords.INPUT_STYLE_TAIL_BATCH;
            } else {
                inputStyle = SuggestedWords.INPUT_STYLE_TYPING;
            }
            mHandler.postUpdateSuggestionStrip(inputStyle);
        }
        if (inputTransaction.didAffectContents()) {
            mSubtypeState.setCurrentSubtypeHasBeenUsed();
        }
    }

    public void hapticAndAudioFeedback(final int code, final int repeatCount,
                                       final HapticEvent hapticEvent) {
        final MainKeyboardView keyboardView = mKeyboardSwitcher.getMainKeyboardView();
        if (keyboardView != null && keyboardView.isInDraggingFinger()) {
            // No need to feedback while finger is dragging.
            return;
        }
        if (repeatCount > 0) {
            // No need to feedback when repeat delete/cursor keys will have no effect.
            switch (code) {
            case KeyCode.DELETE, KeyCode.ARROW_LEFT, KeyCode.ARROW_UP, KeyCode.WORD_LEFT, KeyCode.PAGE_UP:
                if (!mInputLogic.mConnection.canDeleteCharacters())
                    return;
                break;
            case KeyCode.ARROW_RIGHT, KeyCode.ARROW_DOWN, KeyCode.WORD_RIGHT, KeyCode.PAGE_DOWN:
                if (!mInputLogic.mConnection.hasTextAfterCursor())
                    return;
                break;
            }
            // TODO: Use event time that the last feedback has been generated instead of relying on
            // a repeat count to thin out feedback.
            if (repeatCount % PERIOD_FOR_AUDIO_AND_HAPTIC_FEEDBACK_IN_KEY_REPEAT == 0) {
                return;
            }
        }
        final AudioAndHapticFeedbackManager feedbackManager =
                AudioAndHapticFeedbackManager.getInstance();

        feedbackManager.performHapticFeedback(keyboardView, hapticEvent);
        feedbackManager.performAudioFeedback(code, hapticEvent);
    }

    // Hooks for hardware keyboard
    @Override
    public boolean onKeyDown(final int keyCode, final KeyEvent keyEvent) {
        if (mKeyboardActionListener.onKeyDown(keyCode, keyEvent))
            return true;
        return super.onKeyDown(keyCode, keyEvent);
    }

    @Override
    public boolean onKeyUp(final int keyCode, final KeyEvent keyEvent) {
        if (mKeyboardActionListener.onKeyUp(keyCode, keyEvent))
            return true;
        return super.onKeyUp(keyCode, keyEvent);
    }

    // onKeyDown and onKeyUp are the main events we are interested in. There are two more events
    // related to handling of hardware key events that we may want to implement in the future:
    // boolean onKeyLongPress(final int keyCode, final KeyEvent event);
    // boolean onKeyMultiple(final int keyCode, final int count, final KeyEvent event);

    // receive ringer mode change.
    private final BroadcastReceiver mRingerModeChangeReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(final Context context, final Intent intent) {
            final String action = intent.getAction();
            if (AudioManager.RINGER_MODE_CHANGED_ACTION.equals(action)) {
                boolean dnd;
                try {
                    dnd = android.provider.Settings.Global.getInt(context.getContentResolver(), "zen_mode") != 0;
                } catch (android.provider.Settings.SettingNotFoundException e) {
                    dnd = false;
                    Log.w(TAG, "zen_mode setting not found, assuming disabled");
                }
                Log.i(TAG, "ringer mode changed, zen_mode on: "+dnd);
                AudioAndHapticFeedbackManager.getInstance().onRingerModeChanged(dnd);
            }
        }
    };

    public ClipboardHistoryManager getClipboardHistoryManager() {
        return mClipboardHistoryManager;
    }

    void launchSettings() {
        mInputLogic.commitTyped(mSettings.getCurrent(), LastComposedWord.NOT_A_SEPARATOR);
        requestHideSelf(0);
        final MainKeyboardView mainKeyboardView = mKeyboardSwitcher.getMainKeyboardView();
        if (mainKeyboardView != null) {
            mainKeyboardView.closing();
        }
        final Intent intent = new Intent();
        intent.setClass(LatinIME.this, SettingsActivity2.class);
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED
                | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        startActivity(intent);
    }

    public void launchEmojiSearch() {
        Log.d("emoji-search", "before activity launch");
        startActivity(new Intent().setClass(this, EmojiSearchActivity.class)
                          .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK|Intent.FLAG_ACTIVITY_MULTIPLE_TASK));
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && EmojiSearchActivity.EMOJI_SEARCH_DONE_ACTION.equals(intent.getAction()) && ! isEmojiSearch()) {
            if (intent.getBooleanExtra(EmojiSearchActivity.IME_CLOSED_KEY, false)) {
                requestHideSelf(0);
            } else {
                mHandler.postDelayed(() -> KeyboardSwitcher.getInstance().setEmojiKeyboard(), 100);
                if (intent.hasExtra(EmojiSearchActivity.EMOJI_KEY)) {
                     onTextInput(intent.getStringExtra(EmojiSearchActivity.EMOJI_KEY));
                }
            }

            stopSelf(startId); // Allow the service to be destroyed when unbound
            return START_NOT_STICKY;
        }

        return super.onStartCommand(intent, flags, startId);
    }

    public boolean isEmojiSearch() {
        return getEmojiSearchActivityHeight() > 0;
    }

    private int getEmojiSearchActivityHeight() {
        return EmojiSearchActivity.Companion.decodePrivateImeOptions(getCurrentInputEditorInfo()).height();
    }

    public void dumpDictionaryForDebug(final String dictName) {
        if (!mDictionaryFacilitator.isActive()) {
            resetDictionaryFacilitatorIfNecessary();
        }
        mDictionaryFacilitator.dumpDictionaryForDebug(dictName);
    }

    public void debugDumpStateAndCrashWithException(final String context) {
        final SettingsValues settingsValues = mSettings.getCurrent();
        String s = settingsValues.toString() + "\nAttributes : " + settingsValues.mInputAttributes +
                "\nContext : " + context;
        throw new RuntimeException(s);
    }

    @Override
    protected void dump(final FileDescriptor fd, final PrintWriter fout, final String[] args) {
        super.dump(fd, fout, args);

        Printer p = new PrintWriterPrinter(fout);
        p.println("LatinIME state :");
        p.println("  VersionCode = " + BuildConfig.VERSION_CODE);
        p.println("  VersionName = " + BuildConfig.VERSION_NAME);
        Keyboard keyboard = mKeyboardSwitcher.getKeyboard();
        KeyboardMode keyboardMode = keyboard != null ? keyboard.mId.getMode() : null;
        p.println("  Keyboard mode = " + keyboardMode);
        SettingsValues settingsValues = mSettings.getCurrent();
        p.println(settingsValues.dump());
        p.println(mDictionaryFacilitator.dump(this));
    }

    // slightly modified from Simple Keyboard: https://github.com/rkkr/simple-keyboard/blob/master/app/src/main/java/rkr/simplekeyboard/inputmethod/latin/LatinIME.java
    @SuppressWarnings("deprecation")
    private void setNavigationBarColor() {
        final SettingsValues settingsValues = mSettings.getCurrent();
        if (!settingsValues.mCustomNavBarColor)
            return;
        final int color = settingsValues.mColors.get(ColorType.NAVIGATION_BAR);
        final Window window = getWindow().getWindow();
        if (window == null)
            return;
        mOriginalNavBarColor = window.getNavigationBarColor();
        window.setNavigationBarColor(color);

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O)
            return;
        final View view = window.getDecorView();
        mOriginalNavBarFlags = view.getSystemUiVisibility();
        if (ColorUtilKt.isBrightColor(color)) {
            view.setSystemUiVisibility(mOriginalNavBarFlags | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        } else {
            view.setSystemUiVisibility(mOriginalNavBarFlags & ~View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        }
    }

    @SuppressWarnings("deprecation")
    private void clearNavigationBarColor() {
        final SettingsValues settingsValues = mSettings.getCurrent();
        if (!settingsValues.mCustomNavBarColor)
            return;
        final Window window = getWindow().getWindow();
        if (window == null) {
            return;
        }
        window.setNavigationBarColor(mOriginalNavBarColor);

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O)
            return;
        final View view = window.getDecorView();
        view.setSystemUiVisibility(mOriginalNavBarFlags);
    }

    // On HUAWEI devices with Android 12: a white bar may appear in landscape mode (issue #231)
    // We therefore need to make the color of the status bar transparent
    private void workaroundForHuaweiStatusBarIssue() {
        final Window window = getWindow().getWindow();
        if (window == null) {
            return;
        }
        if (Build.VERSION.SDK_INT == Build.VERSION_CODES.S && Build.MANUFACTURER.equals("HUAWEI")) {
            window.setStatusBarColor(Color.TRANSPARENT);
        }
    }

    @SuppressLint("SwitchIntDef")
    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        switch (level) {
            case TRIM_MEMORY_RUNNING_LOW, TRIM_MEMORY_RUNNING_CRITICAL, TRIM_MEMORY_COMPLETE -> {
                KeyboardLayoutSet.Companion.onSystemLocaleChanged(); // clears caches, nothing else
                mKeyboardSwitcher.trimMemory();
            }
            // deallocateMemory always called on hiding, and should not be called when showing
        }
    }

    public void setGestureDataGatheringMode(EditorInfo editorInfo, boolean restarting) {
        // only for gesture data gathering, remove when data gathering phase is done (end of 2026 latest)
        if (GestureDataGatheringSettings.INSTANCE.isInActiveGatheringMode(editorInfo)) {
            mDictionaryFacilitator = GestureDataGatheringKt.getGestureDataActiveFacilitator();
            GestureDataGatheringKt.useBackgroundGathering = false;
            mKeyboardSwitcher.setBackgroundGatheringIndicator(false, false, false);
        } else {
            mDictionaryFacilitator = mOriginalDictionaryFacilitator;

            // no active mode, check for background mode
            boolean useBackground = GestureDataGatheringKt.setUseBackgroundGathering(this, editorInfo);
            mKeyboardSwitcher.setBackgroundGatheringIndicator(useBackground, false, false);
            // restarting means we're still in the same field, so don't clear anything in discard-by-default mode
            if (!restarting || !GestureDataGatheringSettings.INSTANCE.isDiscardByDefault(this))
                BackgroundGatheringCache.saveOrClear(this);
        }
        GestureDataGatheringSettings.INSTANCE.showEndNotificationIfNecessary(this); // will do nothing for a long time
        mInputLogic.setFacilitator(mDictionaryFacilitator);
    }
}
