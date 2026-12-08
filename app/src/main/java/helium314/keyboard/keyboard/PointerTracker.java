/*
 * Copyright (C) 2010 The Android Open Source Project
 * modified
 * SPDX-License-Identifier: Apache-2.0 AND GPL-3.0-only
 */

package helium314.keyboard.keyboard;

import static java.lang.Math.abs;

import android.content.res.Resources;
import android.content.res.TypedArray;
import android.os.SystemClock;
import android.view.MotionEvent;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import helium314.keyboard.event.HapticEvent;
import helium314.keyboard.keyboard.internal.BatchInputArbiter;
import helium314.keyboard.keyboard.internal.BatchInputArbiter.BatchInputArbiterListener;
import helium314.keyboard.keyboard.internal.BogusMoveEventDetector;
import helium314.keyboard.keyboard.internal.DrawingProxy;
import helium314.keyboard.keyboard.internal.GestureEnabler;
import helium314.keyboard.keyboard.internal.GestureStrokeDrawingParams;
import helium314.keyboard.keyboard.internal.GestureStrokeDrawingPoints;
import helium314.keyboard.keyboard.internal.GestureStrokeRecognitionParams;
import helium314.keyboard.keyboard.internal.PointerTrackerQueue;
import helium314.keyboard.keyboard.internal.TimerProxy;
import helium314.keyboard.keyboard.internal.TypingTimeRecorder;
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode;
import helium314.keyboard.latin.R;
import helium314.keyboard.latin.common.Constants;
import helium314.keyboard.latin.common.CoordinateUtils;
import helium314.keyboard.latin.common.InputPointers;
import helium314.keyboard.latin.define.DebugFlags;
import helium314.keyboard.latin.settings.Settings;
import helium314.keyboard.latin.settings.SettingsValues;
import helium314.keyboard.latin.utils.KtxKt;
import helium314.keyboard.latin.utils.Log;

import java.util.ArrayList;
import java.util.Locale;
import java.util.WeakHashMap;

public final class PointerTracker implements PointerTrackerQueue.Element,
        BatchInputArbiterListener {
    private static final String TAG = PointerTracker.class.getSimpleName();
    private static final boolean DEBUG_EVENT = false;
    private static final boolean DEBUG_MOVE_EVENT = false;
    private static final boolean DEBUG_LISTENER = false;
    private static final boolean DEBUG_MODE = DebugFlags.DEBUG_ENABLED || DEBUG_EVENT;

    static final class PointerTrackerParams {
        public final boolean mKeySelectionByDraggingFinger;
        public final int mTouchNoiseThresholdTime;
        public final int mTouchNoiseThresholdDistance;
        public final int mSuppressKeyPreviewAfterBatchInputDuration;
        public final int mKeyRepeatStartTimeout;
        public final int mKeyRepeatInterval;

        public PointerTrackerParams(final TypedArray mainKeyboardViewAttr) {
            mKeySelectionByDraggingFinger = mainKeyboardViewAttr.getBoolean(
                    R.styleable.MainKeyboardView_keySelectionByDraggingFinger, false);
            mTouchNoiseThresholdTime = mainKeyboardViewAttr.getInt(
                    R.styleable.MainKeyboardView_touchNoiseThresholdTime, 0);
            mTouchNoiseThresholdDistance = mainKeyboardViewAttr.getDimensionPixelSize(
                    R.styleable.MainKeyboardView_touchNoiseThresholdDistance, 0);
            mSuppressKeyPreviewAfterBatchInputDuration = mainKeyboardViewAttr.getInt(
                    R.styleable.MainKeyboardView_suppressKeyPreviewAfterBatchInputDuration, 0);
            mKeyRepeatStartTimeout = mainKeyboardViewAttr.getInt(
                    R.styleable.MainKeyboardView_keyRepeatStartTimeout, 0);
            mKeyRepeatInterval = mainKeyboardViewAttr.getInt(
                    R.styleable.MainKeyboardView_keyRepeatInterval, 0);
        }
    }

    // map to store static objects that should be unique for each DrawingProxy (i.e. MainKeyboardView as of now)
    // this is a workaround, so we can have a MainKeyboardView in emoji and clipboard views too
    // but it will not allow two simultaneously displayed MainKeyboardViews
    private static final WeakHashMap<DrawingProxy, Object[]> sProxyMap = new WeakHashMap<>(4);

    // called when creating a new InputView
    // not sure why this is necessary... maybe misunderstanding regarding WeakHashMap?
    public static void clearOldViewData() {
        sProxyMap.clear();
    }

    public static void switchTo(DrawingProxy drawingProxy) {
        sDrawingProxy = drawingProxy;
        final Object[] thatArray = sProxyMap.get(drawingProxy); // if it's null, the view we're switching to should not exist
        sParams = (PointerTrackerParams) thatArray[0];
        sGestureStrokeRecognitionParams = (GestureStrokeRecognitionParams) thatArray[1];
        sGestureStrokeDrawingParams = (GestureStrokeDrawingParams) thatArray[2];
        sTypingTimeRecorder = (TypingTimeRecorder) thatArray[3];
        sTimerProxy = (TimerProxy) thatArray[4];
        //noinspection unchecked
        sTrackers = (ArrayList<PointerTracker>) thatArray[5];
    }

    private static final GestureEnabler sGestureEnabler = new GestureEnabler();

    // Parameters for pointer handling.
    private static PointerTrackerParams sParams;
    private static final int sPointerStep = KtxKt.dpToPx(10, Resources.getSystem());
    private static GestureStrokeRecognitionParams sGestureStrokeRecognitionParams;
    private static GestureStrokeDrawingParams sGestureStrokeDrawingParams;

    private static ArrayList<PointerTracker> sTrackers = new ArrayList<>();
    private static final PointerTrackerQueue sPointerTrackerQueue = new PointerTrackerQueue();

    public final int mPointerId;

    private static DrawingProxy sDrawingProxy;
    private static TimerProxy sTimerProxy;
    private static KeyboardActionListener sListener = KeyboardActionListener.EMPTY_LISTENER;

    // The {@link KeyDetector} is set whenever the down event is processed. Also this is updated
    // when new {@link Keyboard} is set by {@link #setKeyDetector(KeyDetector)}.
    private KeyDetector mKeyDetector = new KeyDetector();
    private Keyboard mKeyboard;
    private final BogusMoveEventDetector mBogusMoveEventDetector = new BogusMoveEventDetector();

    private boolean mIsDetectingGesture = false; // per PointerTracker.
    private static boolean sInGesture = false;
    private static TypingTimeRecorder sTypingTimeRecorder;

    // The position and time at which first down event occurred.
    private long mDownTime;
    @NonNull
    private final int[] mDownCoordinates = CoordinateUtils.newInstance();
    private long mUpTime;

    // The current key where this pointer is.
    private Key mCurrentKey = null;
    // The position where the current key was recognized for the first time.
    private int mKeyX;
    private int mKeyY;

    // Last pointer position.
    private int mLastX;
    private int mLastY;
    private int mStartX;
    private int mStartY;
    private long mStartTime;
    private boolean mInHorizontalSwipe = false;
    private boolean mInVerticalSwipe = false;

    // true if keyboard layout has been changed.
    private boolean mKeyboardLayoutHasBeenChanged;
    private int keyboardChangeOccupiedHeightDifference;

    // true if this pointer is no longer triggering any action because it has been canceled.
    private boolean mIsTrackingForActionDisabled;

    // the popup keys panel currently being shown. equals null if no panel is active.
    private PopupKeysPanel mPopupKeysPanel;

    // true if this pointer is in the dragging finger mode.
    private boolean mIsInDraggingFinger = false;
    // true if this pointer is sliding from a modifier key and in the sliding key input mode,
    // so that further modifier keys should be ignored.
    private boolean mIsInSlidingKeyInput = false;
    private static boolean sIsShiftLongPressSuppressed = false;
    // if not a NOT_A_CODE, the key of this code is repeating
    private int mCurrentRepeatingKeyCode = Constants.NOT_A_CODE;

    // true if dragging finger is allowed.
    private boolean mIsAllowedDraggingFinger;
    // true if a keyswipe gesture is enabled and warranted.
    private boolean mKeySwipeAllowed = false;
    private static boolean sInKeySwipe = false;

    // --- Gestes façon Fleksy ---
    // distance minimale (dp) pour les glissements depuis Maj, effacer et ABC ;
    // sur les lettres, distance et durée viennent de FleksySwipeSettings (réglables)
    private static final int sFleksySwipeThreshold = KtxKt.dpToPx(28, Resources.getSystem());
    // true si ce doigt a commencé sur une touche qui accepte les gestes Fleksy
    private boolean mFleksyEligible = false;
    // true si le doigt a mis trop de temps à franchir la distance : ce toucher reste une frappe (pas de faux geste)
    private boolean mFleksySwipeExpired = false;
    // direction du geste en cours (0 = aucun geste)
    private int mFleksyDirection = 0;
    // nombre de doigts en glissement vertical vers le haut / vers le bas (geste à deux pouces)
    private static int sFleksyVerticalUpCount = 0;
    private static int sFleksyVerticalDownCount = 0;
    // direction du geste à deux doigts détecté (0 = aucun), et s'il a déjà été exécuté
    private static int sFleksyTwoFingerDirection = 0;
    private static boolean sFleksyTwoFingerHandled = false;
    // true si ce doigt a commencé sur Maj : un glissement vers la droite ouvre les emojis
    private boolean mShiftSwipeCandidate = false;
    // true si ce doigt a commencé sur effacer : un glissement vers le haut fait un retour à la ligne
    private boolean mDeleteSwipeCandidate = false;
    private boolean mEmojiExitSwipeCandidate = false;
    // Appui long en deux temps (façon Fleksy) : 1) clavier des symboles, 2) lettres spéciales si le doigt reste immobile
    private int mFleksyLongPressStage = 0; // 0 : rien, 1 : symboles affichés
    @Nullable private Key mFleksyLongPressKey; // lettre d'origine
    private int mFleksyStageX;
    private int mFleksyStageY;
    private static final int sFleksyStillSlop = KtxKt.dpToPx(14, Resources.getSystem());
    // touche dont le panneau d'appui long est affiché (pour passer au panneau d'une autre lettre en glissant)
    @Nullable private Key mPopupSourceKey;
    private static final int sPopupSwitchMargin = KtxKt.dpToPx(4, Resources.getSystem());

    // Touchpad mode for cursor control
    private final TouchpadHandler mTouchpadHandler = new TouchpadHandler();

    private final BatchInputArbiter mBatchInputArbiter;
    private final GestureStrokeDrawingPoints mGestureStrokeDrawingPoints;

    // TODO: Add PointerTrackerFactory singleton and move some class static methods into it.
    public static void init(final TypedArray mainKeyboardViewAttr, final TimerProxy timerProxy,
            final DrawingProxy drawingProxy) {
        sParams = new PointerTrackerParams(mainKeyboardViewAttr);
        sGestureStrokeRecognitionParams = new GestureStrokeRecognitionParams(mainKeyboardViewAttr);
        sGestureStrokeDrawingParams = new GestureStrokeDrawingParams(mainKeyboardViewAttr);
        sTypingTimeRecorder = new TypingTimeRecorder(
                sGestureStrokeRecognitionParams.mStaticTimeThresholdAfterFastTyping,
                sParams.mSuppressKeyPreviewAfterBatchInputDuration);

        final Resources res = mainKeyboardViewAttr.getResources();
        BogusMoveEventDetector.init(res);

        sTimerProxy = timerProxy;
        sDrawingProxy = drawingProxy;
        sTrackers = new ArrayList<>();

        sProxyMap.put(drawingProxy, new Object[] {
                sParams,
                sGestureStrokeRecognitionParams,
                sGestureStrokeDrawingParams,
                sTypingTimeRecorder,
                sTimerProxy,
                sTrackers
        });
    }

    // Note that this method is called from a non-UI thread.
    public static void setMainDictionaryAvailability(final boolean mainDictionaryAvailable) {
        sGestureEnabler.setMainDictionaryAvailability(mainDictionaryAvailable);
    }

    public static void setGestureHandlingEnabledByUser(final boolean gestureHandlingEnabledByUser) {
        sGestureEnabler.setGestureHandlingEnabledByUser(gestureHandlingEnabledByUser);
    }

    public static PointerTracker getPointerTracker(final int id) {
        final ArrayList<PointerTracker> trackers = sTrackers;

        // Create pointer trackers until we can get 'id+1'-th tracker, if needed.
        for (int i = trackers.size(); i <= id; i++) {
            final PointerTracker tracker = new PointerTracker(i);
            trackers.add(tracker);
        }

        return trackers.get(id);
    }

    public static boolean isAnyInDraggingFinger() {
        return sPointerTrackerQueue.isAnyInDraggingFinger();
    }

    public static void cancelAllPointerTrackers() {
        sPointerTrackerQueue.cancelAllPointerTrackers();
    }

    public static void suppressShiftLongPress() {
        sIsShiftLongPressSuppressed = true;
    }

    public static void setKeyboardActionListener(final KeyboardActionListener listener) {
        sListener = listener;
    }

    public static void setKeyDetector(final KeyDetector keyDetector) {
        final Keyboard keyboard = keyDetector.getKeyboard();
        if (keyboard == null) {
            return;
        }
        final int trackersSize = sTrackers.size();
        for (int i = 0; i < trackersSize; ++i) {
            final PointerTracker tracker = sTrackers.get(i);
            tracker.setKeyDetectorInner(keyDetector);
        }
        sGestureEnabler.setPasswordMode(keyboard.mId.isPasswordInput());
    }

    public static void setReleasedKeyGraphicsToAllKeys() {
        final int trackersSize = sTrackers.size();
        for (int i = 0; i < trackersSize; ++i) {
            final PointerTracker tracker = sTrackers.get(i);
            tracker.setReleasedKeyGraphics(tracker.getKey(), true);
        }
    }

    public static void dismissAllPopupKeysPanels() {
        final int trackersSize = sTrackers.size();
        for (int i = 0; i < trackersSize; ++i) {
            final PointerTracker tracker = sTrackers.get(i);
            tracker.dismissPopupKeysPanel();
        }
    }

    private PointerTracker(final int id) {
        mPointerId = id;
        mBatchInputArbiter = new BatchInputArbiter(id, sGestureStrokeRecognitionParams);
        mGestureStrokeDrawingPoints = new GestureStrokeDrawingPoints(sGestureStrokeDrawingParams);
    }

    // Returns true if keyboard has been changed by this callback.
    private boolean callListenerOnPressAndCheckKeyboardLayoutChange(@NonNull final Key key, final int repeatCount) {
        // While gesture input is going on, this method should be a no-operation. But when gesture
        // input has been canceled, <code>sInGesture</code> and <code>mIsDetectingGesture</code>
        // are set to false. To keep this method is a no-operation,
        // <code>mIsTrackingForActionDisabled</code> should also be taken account of.
        if (sInGesture || mIsDetectingGesture || mIsTrackingForActionDisabled) {
            return false;
        }
        final boolean ignoreModifierKey = mIsInDraggingFinger && key.isModifier();
        if (DEBUG_LISTENER) {
            Log.d(TAG, String.format(Locale.US, "[%d] onPress    : %s%s%s%s", mPointerId,
                Constants.printableCode(key.getCode()),
                ignoreModifierKey ? " ignoreModifier" : "",
                key.isEnabled() ? "" : " disabled",
                repeatCount > 0 ? " repeatCount=" + repeatCount : "")
            );
        }
        if (ignoreModifierKey) {
            return false;
        }
        if (key.isEnabled()) {
            final HapticEvent hapticEvent = repeatCount == 0 ? HapticEvent.KEY_PRESS : HapticEvent.KEY_REPEAT;
            sListener.onPressKey(key.getCode(), repeatCount, getActivePointerTrackerCount(), hapticEvent);
            final boolean keyboardLayoutHasBeenChanged = mKeyboardLayoutHasBeenChanged;
            mKeyboardLayoutHasBeenChanged = false;
            sTimerProxy.startTypingStateTimer(key);
            return keyboardLayoutHasBeenChanged;
        }
        return false;
    }

    // Note that we need primaryCode argument because the keyboard may in shifted state and the
    // primaryCode is different from {@link Key#mKeyCode}.
    private void callListenerOnCodeInput(final Key key, final int primaryCode, final int x,
            final int y, final long eventTime, final boolean isKeyRepeat) {
        int keyCode = key.getCode();
        final boolean ignoreModifierKey = mIsInDraggingFinger && key.isModifier()
                && keyCode != KeyCode.NUMPAD && keyCode != KeyCode.DPAD; // we allow these to be activated from sliding input
        final boolean altersCode = key.altCodeWhileTyping() && sTimerProxy.isTypingState() && !isClearlyInsideKey(key, x, y);
        final int code = altersCode ? key.getAltCode() : primaryCode;
        if (DEBUG_LISTENER) {
            final String output = code == KeyCode.MULTIPLE_CODE_POINTS
                    ? key.getOutputText() : Constants.printableCode(code);
            Log.d(TAG, String.format(Locale.US, "[%d] onCodeInput: %4d %4d %s%s%s%s", mPointerId, x, y,
                    output, ignoreModifierKey ? " ignoreModifier" : "",
                    altersCode ? " altersCode" : "", key.isEnabled() ? "" : " disabled"));
        }
        if (ignoreModifierKey) {
            return;
        }
        // HeliFlick : pendant la calibration, on mesure où tombe chaque lettre tapée (position sans correction)
        if (!isKeyRepeat && FleksyTouchCalibration.isRecording() && Constants.isValidCoordinate(x)
                && mKeyboard.mId.getElement().isAlphabet() && Character.isLetter(code)) {
            FleksyTouchCalibration.onLetterTap(mKeyDetector.getRawTouchX(x), mKeyboard);
        }
        // Even if the key is disabled, it should respond if it is in the altCodeWhileTyping state.
        if (key.isEnabled() || altersCode) {
            sTypingTimeRecorder.onCodeInput(code, eventTime);
            if (code == KeyCode.MULTIPLE_CODE_POINTS) {
                sListener.onTextInput(key.getOutputText());
            } else if (code != KeyCode.NOT_SPECIFIED) {
                if (mKeyboard.hasProximityCharsCorrection(code)) {
                    sListener.onCodeInput(code, x, y, isKeyRepeat);
                } else {
                    sListener.onCodeInput(code, Constants.NOT_A_COORDINATE, Constants.NOT_A_COORDINATE, isKeyRepeat);
                }
            }
        }
    }

    // Note that we need primaryCode argument because the keyboard may be in shifted state and the
    // primaryCode is different from {@link Key#mKeyCode}.
    private void callListenerOnRelease(final Key key, final int primaryCode, final boolean withSliding) {
        // See the comment at {@link #callListenerOnPressAndCheckKeyboardLayoutChange(Key}}.
        if (sInGesture || mIsDetectingGesture || mIsTrackingForActionDisabled) {
            return;
        }
        final boolean ignoreModifierKey = mIsInDraggingFinger && key.isModifier();
        if (DEBUG_LISTENER) {
            Log.d(TAG, String.format(Locale.US, "[%d] onRelease  : %s%s%s%s", mPointerId,
                    Constants.printableCode(primaryCode),
                    withSliding ? " sliding" : "", ignoreModifierKey ? " ignoreModifier" : "",
                    key.isEnabled() ?  "": " disabled"));
        }
        if (ignoreModifierKey) {
            return;
        }
        if (key.isEnabled()) {
            sListener.onReleaseKey(primaryCode, withSliding);
        }
    }

    private void callListenerOnFinishSlidingInput() {
        if (DEBUG_LISTENER) {
            Log.d(TAG, String.format(Locale.US, "[%d] onFinishSlidingInput", mPointerId));
        }
        sListener.onFinishSlidingInput();
    }

    private void callListenerOnCancelInput() {
        if (DEBUG_LISTENER) {
            Log.d(TAG, String.format(Locale.US, "[%d] onCancelInput", mPointerId));
        }
        sListener.onCancelInput();
    }

    private void setKeyDetectorInner(final KeyDetector keyDetector) {
        final Keyboard keyboard = keyDetector.getKeyboard();
        if (keyboard == null) {
            return;
        }
        if (keyDetector == mKeyDetector && keyboard == mKeyboard) {
            return;
        }
        if (mKeyboard != null) {
            // changing keyboards may change height
            // since y is measured from top of view, this change needs to be considered in some places
            keyboardChangeOccupiedHeightDifference = keyboard.mOccupiedHeight - mKeyboard.mOccupiedHeight;
        }
        mKeyDetector = keyDetector;
        mKeyboard = keyboard;
        // Mark that keyboard layout has been changed.
        mKeyboardLayoutHasBeenChanged = true;
        final int keyWidth = mKeyboard.mMostCommonKeyWidth;
        final int keyHeight = mKeyboard.mMostCommonKeyHeight;
        mBatchInputArbiter.setKeyboardGeometry(keyWidth, mKeyboard.mOccupiedHeight);
        // Keep {@link #mCurrentKey} that comes from previous keyboard. The key preview of
        // {@link #mCurrentKey} will be dismissed by {@setReleasedKeyGraphics(Key)} via
        // {@link onMoveEventInternal(int,int,long)} or {@link #onUpEventInternal(int,int,long)}.
        mBogusMoveEventDetector.setKeyboardGeometry(keyWidth, keyHeight);
    }

    @Override
    public boolean isInDraggingFinger() {
        return mIsInDraggingFinger;
    }

    @Nullable
    public Key getKey() {
        return mCurrentKey;
    }

    @Override
    public boolean isModifier() {
        return mCurrentKey != null && mCurrentKey.isModifier();
    }

    public Key getKeyOn(final int x, final int y) {
        return mKeyDetector.detectHitKey(x, y);
    }

    private void setReleasedKeyGraphics(@Nullable final Key key, final boolean withAnimation) {
        if (key == null) {
            return;
        }

        sDrawingProxy.onKeyReleased(key, withAnimation);

        if (key.isShift()) {
            for (final Key shiftKey : mKeyboard.mShiftKeys) {
                if (shiftKey != key) {
                    sDrawingProxy.onKeyReleased(shiftKey, false);
                }
            }
        }

        if (key.altCodeWhileTyping()) {
            final int altCode = key.getAltCode();
            final Key altKey = mKeyboard.getKey(altCode);
            if (altKey != null) {
                sDrawingProxy.onKeyReleased(altKey, false);
            }
            for (final Key k : mKeyboard.mAltCodeKeysWhileTyping) {
                if (k != key && k.getAltCode() == altCode) {
                    sDrawingProxy.onKeyReleased(k, false);
                }
            }
        }
    }

    private static boolean needsToSuppressKeyPreviewPopup(final long eventTime) {
        if (!sGestureEnabler.shouldHandleGesture()) return false;
        return sTypingTimeRecorder.needsToSuppressKeyPreviewPopup(eventTime);
    }

    private void setPressedKeyGraphics(@Nullable final Key key, final long eventTime) {
        if (key == null) {
            return;
        }

        // Even if the key is disabled, it should respond if it is in the altCodeWhileTyping state.
        final boolean altersCode = key.altCodeWhileTyping() && sTimerProxy.isTypingState();
        final boolean needsToUpdateGraphics = key.isEnabled() || altersCode;
        if (!needsToUpdateGraphics) {
            return;
        }

        final boolean noKeyPreview = sInGesture || needsToSuppressKeyPreviewPopup(eventTime);
        sDrawingProxy.onKeyPressed(key, !noKeyPreview);

        if (key.isShift()) {
            for (final Key shiftKey : mKeyboard.mShiftKeys) {
                if (shiftKey != key) {
                    sDrawingProxy.onKeyPressed(shiftKey, false);
                }
            }
        }

        if (altersCode) {
            final int altCode = key.getAltCode();
            final Key altKey = mKeyboard.getKey(altCode);
            if (altKey != null) {
                sDrawingProxy.onKeyPressed(altKey, false);
            }
            for (final Key k : mKeyboard.mAltCodeKeysWhileTyping) {
                if (k != key && k.getAltCode() == altCode) {
                    sDrawingProxy.onKeyPressed(k, false);
                }
            }
        }
    }

    public GestureStrokeDrawingPoints getGestureStrokeDrawingPoints() {
        return mGestureStrokeDrawingPoints;
    }

    public void getLastCoordinates(@NonNull final int[] outCoords) {
        CoordinateUtils.set(outCoords, mLastX, mLastY);
    }

    public long getDownTime() {
        return mDownTime;
    }

    public void getDownCoordinates(@NonNull final int[] outCoords) {
        CoordinateUtils.copy(outCoords, mDownCoordinates);
    }

    private Key onDownKey(final int x, final int y, final long eventTime) {
        mDownTime = eventTime;
        CoordinateUtils.set(mDownCoordinates, x, y);
        mBogusMoveEventDetector.onDownKey();
        return onMoveToNewKey(onMoveKeyInternal(x, y), x, y);
    }

    private static int getDistance(final int x1, final int y1, final int x2, final int y2) {
        return (int)Math.hypot(x1 - x2, y1 - y2);
    }

    private Key onMoveKeyInternal(final int x, final int y) {
        mBogusMoveEventDetector.onMoveKey(getDistance(x, y, mLastX, mLastY));
        mLastX = x;
        mLastY = y;
        return mKeyDetector.detectHitKey(x, y);
    }

    private Key onMoveKey(final int x, final int y) {
        return onMoveKeyInternal(x, y);
    }

    private Key onMoveToNewKey(final Key newKey, final int x, final int y) {
        mCurrentKey = newKey;
        mKeyX = x;
        mKeyY = y;
        return newKey;
    }

    /* package */ static int getActivePointerTrackerCount() {
        return sPointerTrackerQueue.size();
    }

    private boolean isOldestTrackerInQueue() {
        return sPointerTrackerQueue.getOldestElement() == this;
    }

    // Implements {@link BatchInputArbiterListener}.
    @Override
    public void onStartBatchInput() {
        if (DEBUG_LISTENER) {
            Log.d(TAG, String.format(Locale.US, "[%d] onStartBatchInput", mPointerId));
        }
        sListener.onStartBatchInput();
        dismissAllPopupKeysPanels();
        sTimerProxy.cancelLongPressTimersOf(this);
    }

    private void showGestureTrail() {
        if (mIsTrackingForActionDisabled) {
            return;
        }
        // A gesture floating preview text will be shown at the oldest pointer/finger on the screen.
        sDrawingProxy.showGestureTrail(this, isOldestTrackerInQueue());
    }

    public void updateBatchInputByTimer(final long syntheticMoveEventTime) {
        mBatchInputArbiter.updateBatchInputByTimer(syntheticMoveEventTime, this);
    }

    // Implements {@link BatchInputArbiterListener}.
    @Override
    public void onUpdateBatchInput(final InputPointers aggregatedPointers, final long eventTime) {
        if (DEBUG_LISTENER) {
            Log.d(TAG, String.format(Locale.US, "[%d] onUpdateBatchInput: batchPoints=%d", mPointerId,
                    aggregatedPointers.getPointerSize()));
        }
        sListener.onUpdateBatchInput(aggregatedPointers);
    }

    // Implements {@link BatchInputArbiterListener}.
    @Override
    public void onStartUpdateBatchInputTimer() {
        sTimerProxy.startUpdateBatchInputTimer(this);
    }

    // Implements {@link BatchInputArbiterListener}.
    @Override
    public void onEndBatchInput(final InputPointers aggregatedPointers, final long eventTime) {
        sTypingTimeRecorder.onEndBatchInput(eventTime);
        sTimerProxy.cancelAllUpdateBatchInputTimers();
        if (mIsTrackingForActionDisabled) {
            return;
        }
        if (DEBUG_LISTENER) {
            Log.d(TAG, String.format(Locale.US, "[%d] onEndBatchInput   : batchPoints=%d",
                    mPointerId, aggregatedPointers.getPointerSize()));
        }
        sListener.onEndBatchInput(aggregatedPointers);
    }

    private void cancelBatchInput() {
        cancelAllPointerTrackers();
        mIsDetectingGesture = false;
        if (!sInGesture) {
            return;
        }
        sInGesture = false;
        if (DEBUG_LISTENER) {
            Log.d(TAG, String.format(Locale.US, "[%d] onCancelBatchInput", mPointerId));
        }
        sListener.onCancelBatchInput();
    }

    public void processMotionEvent(final MotionEvent me, final KeyDetector keyDetector) {
        final int action = me.getActionMasked();
        final long eventTime = me.getEventTime();
        if (action == MotionEvent.ACTION_MOVE) {
            // When this pointer is the only active pointer and is showing a popup keys panel,
            // we should ignore other pointers' motion event.
            final boolean shouldIgnoreOtherPointers =
                    isShowingPopupKeysPanel() && getActivePointerTrackerCount() == 1;
            final int pointerCount = me.getPointerCount();
            for (int index = 0; index < pointerCount; index++) {
                final int id = me.getPointerId(index);
                if (shouldIgnoreOtherPointers && id != mPointerId) {
                    continue;
                }
                final int x = (int)me.getX(index);
                final int y = (int)me.getY(index);
                final PointerTracker tracker = getPointerTracker(id);
                tracker.onMoveEvent(x, y, eventTime, me);
            }
            return;
        }
        final int index = me.getActionIndex();
        final int x = (int)me.getX(index);
        final int y = (int)me.getY(index);
        switch (action) {
            case MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> onDownEvent(x, y, eventTime, keyDetector);
            case MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> onUpEvent(x, y, eventTime);
            case MotionEvent.ACTION_CANCEL -> onCancelEvent(x, y, eventTime);
        }
    }

    private void onDownEvent(final int x, final int y, final long eventTime,
            final KeyDetector keyDetector) {
        setKeyDetectorInner(keyDetector);
        if (DEBUG_EVENT) {
            printTouchEvent("onDownEvent:", x, y, eventTime);
        }
        mFleksyEligible = false;
        mFleksyDirection = 0;
        mFleksySwipeExpired = false;
        mShiftSwipeCandidate = false;
        mDeleteSwipeCandidate = false;
        mEmojiExitSwipeCandidate = false;
        mPopupSourceKey = null;
        mFleksyLongPressStage = 0;
        mFleksyLongPressKey = null;
        // Naive up-to-down noise filter.
        final long deltaT = eventTime - mUpTime;
        if (deltaT < sParams.mTouchNoiseThresholdTime) {
            final int distance = getDistance(x, y, mLastX, mLastY);
            if (distance < sParams.mTouchNoiseThresholdDistance) {
                if (DEBUG_MODE)
                    Log.w(TAG, String.format(Locale.US, "[%d] onDownEvent:"
                            + " ignore potential noise: time=%d distance=%d",
                            mPointerId, deltaT, distance));
                cancelTrackingForAction();
                return;
            }
        }

        final Key key = getKeyOn(x, y);
        mBogusMoveEventDetector.onActualDownEvent(x, y);
        if (key != null && key.isModifier()) {
            if (sInGesture) {
                // Make sure not to interrupt an active gesture
                return;
            } else {
                // Before processing a down event of modifier key, all pointers
                // already being tracked should be released.
                sPointerTrackerQueue.releaseAllPointers(eventTime);
            }
        }
        sPointerTrackerQueue.add(this);
        onDownEventInternal(x, y, eventTime);
        if (!sGestureEnabler.shouldHandleGesture()) {
            return;
        }
        // A gesture should start only from a non-modifier key. Note that the gesture detection is
        // disabled when the key is repeating.
        mIsDetectingGesture = (mKeyboard != null) && mKeyboard.mId.getElement().isAlphabet()
                && key != null && !key.isModifier() && !mKeySwipeAllowed && !sInKeySwipe
                && !mFleksyEligible;
        if (mIsDetectingGesture) {
            mBatchInputArbiter.addDownEventPoint(x, y, eventTime,
                    sTypingTimeRecorder.getLastLetterTypingTime(), getActivePointerTrackerCount());
            mGestureStrokeDrawingPoints.onDownEvent(
                    x, y, mBatchInputArbiter.getElapsedTimeSinceFirstDown(eventTime));
        }
    }

    /* package */ boolean isShowingPopupKeysPanel() {
        return (mPopupKeysPanel != null);
    }

    private void dismissPopupKeysPanel() {
        if (isShowingPopupKeysPanel()) {
            mPopupKeysPanel.dismissPopupKeysPanel();
            mPopupKeysPanel = null;
        }
    }

    private void onDownEventInternal(final int x, final int y, final long eventTime) {
        Key key = onDownKey(x, y, eventTime);
        // Key selection by dragging finger is allowed when 1) key selection by dragging finger is
        // enabled by configuration, 2) this pointer starts dragging from modifier key, or 3) this
        // pointer's KeyDetector always allows key selection by dragging finger, such as
        // {@link PopupKeysKeyboard}.
        mIsAllowedDraggingFinger = sParams.mKeySelectionByDraggingFinger
                || (key != null && key.isModifier())
                || mKeyDetector.alwaysAllowsKeySelectionByDraggingFinger();
        if (key != null && isSwiper(key.getCode()) && !sInGesture) {
            mKeySwipeAllowed = true;
            sInKeySwipe = true;
        }
        mKeyboardLayoutHasBeenChanged = false;
        mIsTrackingForActionDisabled = false;
        resetKeySelectionByDraggingFinger();
        if (key != null) {
            // This onPress call may have changed keyboard layout. Those cases are detected at
            // {@link #setKeyboard}. In those cases, we should update key according to the new
            // keyboard layout.
            // Also height difference between keyboards needs to be considered.
            if (callListenerOnPressAndCheckKeyboardLayoutChange(key, 0)) {
                final int yOffset = keyboardChangeOccupiedHeightDifference;
                keyboardChangeOccupiedHeightDifference = 0;
                CoordinateUtils.set(mDownCoordinates, x, y + yOffset);
                key = onDownKey(x, y + yOffset, eventTime);
            }

            startRepeatKey(key);
            startLongPressTimer(key);
            setPressedKeyGraphics(key, eventTime);
            mStartX = x;
            mStartY = y;
            mStartTime = SystemClock.elapsedRealtime();
        }
        // Gestes Fleksy : premier doigt posé -> on remet à zéro l'état du geste à deux doigts
        if (getActivePointerTrackerCount() <= 1) {
            sFleksyVerticalUpCount = 0;
            sFleksyVerticalDownCount = 0;
            sFleksyTwoFingerDirection = 0;
            sFleksyTwoFingerHandled = false;
        }
        mFleksyEligible = isFleksyEligible(key);
        mShiftSwipeCandidate = key != null && key.getCode() == KeyCode.SHIFT && mKeyboard != null
                && mKeyboard.mId.getElement().isAlphaOrSymbol() && !sInGesture;
        // touche ABC de la barre des emojis : glisser vers le haut ramène aux lettres (même geste que pour y entrer)
        mEmojiExitSwipeCandidate = key != null && key.getCode() == KeyCode.ALPHA && mKeyboard != null
                && mKeyboard.mId.getElement() == KeyboardElement.EMOJI_BOTTOM_ROW;
        mDeleteSwipeCandidate = key != null && key.getCode() == KeyCode.DELETE && !sInGesture;
    }

    /** Glissement vers le haut depuis effacer : retour à la ligne. Renvoie true si le geste a été exécuté. */
    private boolean handleDeleteSwipeUp(final int x, final int y) {
        if (!mDeleteSwipeCandidate || mInHorizontalSwipe) return false;
        final int dX = x - mStartX;
        final int dY = y - mStartY;
        if (-dY < sFleksySwipeThreshold || -dY < 2 * abs(dX)) return false;
        mDeleteSwipeCandidate = false;
        sTimerProxy.cancelKeyTimersOf(this);
        setReleasedKeyGraphics(mCurrentKey, false);
        sListener.onReleaseKey(KeyCode.DELETE, false);
        if (mKeySwipeAllowed) {
            mKeySwipeAllowed = false;
            sInKeySwipe = false;
        }
        cancelTrackingForAction();
        // champ multiligne : saut de ligne ; recherche, formulaire… : Entrée (valider)
        sListener.onFleksyNewlineOrEnter();
        sListener.onCustomRequest(KeyboardActionListener.CustomAction.PERFORM_HAPTIC);
        return true;
    }

    /** Appui long, 1er temps : affiche le clavier des symboles sous le doigt, qui peut glisser jusqu'au symbole voulu. */
    private void startFleksySymbols(@NonNull final Key letter) {
        mFleksyLongPressKey = letter;
        mFleksyLongPressStage = 1;
        setReleasedKeyGraphics(letter, false);
        sListener.onReleaseKey(letter.getCode(), true);
        sListener.onCustomRequest(KeyboardActionListener.CustomAction.PERFORM_HAPTIC);
        mIsAllowedDraggingFinger = true;
        mCurrentKey = null;
        sListener.onCodeInput(KeyCode.SYMBOL, Constants.NOT_A_COORDINATE, Constants.NOT_A_COORDINATE, false);
        // le clavier a changé : la hauteur peut être différente, les coordonnées partent du haut de la vue
        final int x = mLastX;
        final int y = mLastY + keyboardChangeOccupiedHeightDifference;
        keyboardChangeOccupiedHeightDifference = 0;
        mFleksyStageX = x;
        mFleksyStageY = y;
        mStartX = x;
        mStartY = y;
        final Key symbol = onMoveKey(x, y);
        if (symbol != null) processDraggingFingerInToNewKey(symbol, x, y, SystemClock.uptimeMillis());
        // délai avant les lettres spéciales (réglable dans « Barre d'outils et appui long »)
        sTimerProxy.cancelLongPressTimersOf(this); // remplace le minuteur lancé pour la touche symbole
        sTimerProxy.startLongPressTimerOf(this, helium314.keyboard.latin.suggestions.FleksyToolbarSizes.getAccentDelayMs());
    }

    /** Appui long, 2e temps : retour aux lettres et panneau des lettres spéciales de la lettre d'origine. */
    private void showFleksyAccents() {
        final Key source = mFleksyLongPressKey;
        mFleksyLongPressStage = 0;
        mFleksyLongPressKey = null;
        if (source == null) return;
        setReleasedKeyGraphics(mCurrentKey, false);
        sListener.onCodeInput(KeyCode.ALPHA, Constants.NOT_A_COORDINATE, Constants.NOT_A_COORDINATE, false);
        keyboardChangeOccupiedHeightDifference = 0;
        Key key = mKeyDetector.detectHitKey(source.getX() + source.getWidth() / 2, source.getY() + source.getHeight() / 2);
        if (key == null || key.getCode() != source.getCode() || key.getPopupKeys() == null) key = source;
        mCurrentKey = key;
        final PopupKeysPanel panel = sDrawingProxy.showPopupKeysKeyboard(key, this);
        if (panel == null) return;
        panel.onDownEvent(clampToPopupX(panel, panel.translateX(mLastX)), clampToPopupY(panel, panel.translateY(mLastY)),
                mPointerId, SystemClock.uptimeMillis());
        mPopupKeysPanel = panel;
        mPopupSourceKey = key;
        sListener.onCustomRequest(KeyboardActionListener.CustomAction.PERFORM_HAPTIC);
    }

    /** Fin de l'appui long en symboles (doigt levé ou annulé) : retour au clavier des lettres. */
    private void endFleksySymbols() {
        if (mFleksyLongPressStage == 0) return;
        mFleksyLongPressStage = 0;
        mFleksyLongPressKey = null;
        sListener.onCodeInput(KeyCode.ALPHA, Constants.NOT_A_COORDINATE, Constants.NOT_A_COORDINATE, false);
    }

    /** Barre des emojis : glisser vers le haut depuis ABC revient aux lettres. */
    private boolean handleEmojiExitSwipe(final int x, final int y) {
        if (!mEmojiExitSwipeCandidate) return false;
        final int dX = x - mStartX;
        final int dY = y - mStartY;
        if (-dY < sFleksySwipeThreshold || -dY < 2 * abs(dX)) {
            mLastX = x;
            mLastY = y;
            return true; // reste appuyée en attendant
        }
        mEmojiExitSwipeCandidate = false;
        sTimerProxy.cancelKeyTimersOf(this);
        setReleasedKeyGraphics(mCurrentKey, false);
        cancelTrackingForAction();
        sListener.onCodeInput(KeyCode.ALPHA, Constants.NOT_A_COORDINATE, Constants.NOT_A_COORDINATE, false);
        return true;
    }

    /** Appui long : en glissant (sans lever le doigt) sur une autre lettre, son panneau remplace le précédent. */
    private boolean maybeSwitchPopupKey(final int x, final int y) {
        final Key source = mPopupSourceKey;
        if (source == null || !(mPopupKeysPanel instanceof PopupKeysKeyboardView)) return false;
        final PopupKeysKeyboardView view = (PopupKeysKeyboardView) mPopupKeysPanel;
        final Keyboard popupKeyboard = view.getKeyboard();
        if (popupKeyboard == null) return false;
        // doigt dans le panneau (ou au-dessus) : choix normal d'une variante
        final int panelBottom = view.getPaddingTop() + popupKeyboard.mOccupiedHeight + sPopupSwitchMargin;
        if (mPopupKeysPanel.translateY(y) < panelBottom) return false;
        final Key key = mKeyDetector.detectHitKey(x, y);
        if (key == null || key == source || !isFleksyEligible(key)
                || key.getPopupKeys() == null || key.hasNoPanelAutoPopupKey()) return false;
        // seulement en glissant le long de la même rangée : monter vers le panneau ne change pas de lettre
        if (key.getY() != source.getY()) return false;

        dismissPopupKeysPanel();
        mLastX = x;
        mLastY = y;
        mCurrentKey = key;
        final PopupKeysPanel panel = sDrawingProxy.showPopupKeysKeyboard(key, this);
        if (panel == null) {
            mPopupSourceKey = null;
            return false;
        }
        panel.onDownEvent(clampToPopupX(panel, panel.translateX(x)), clampToPopupY(panel, panel.translateY(y)),
                mPointerId, SystemClock.uptimeMillis());
        mPopupKeysPanel = panel;
        mPopupSourceKey = key;
        sListener.onCustomRequest(KeyboardActionListener.CustomAction.PERFORM_HAPTIC);
        return true;
    }

    /** Façon Fleksy : pendant un appui long, le doigt peut glisser n'importe où (même sur d'autres lettres),
     *  c'est toujours la variante la plus proche du panneau qui est choisie. */
    private static int clampToPopupX(final PopupKeysPanel panel, final int x) {
        if (!(panel instanceof PopupKeysKeyboardView)) return x;
        final PopupKeysKeyboardView view = (PopupKeysKeyboardView) panel;
        final Keyboard keyboard = view.getKeyboard();
        if (keyboard == null) return x;
        final int min = view.getPaddingLeft();
        final int max = min + keyboard.mOccupiedWidth - 1;
        return Math.max(min, Math.min(x, max));
    }

    private static int clampToPopupY(final PopupKeysPanel panel, final int y) {
        if (!(panel instanceof PopupKeysKeyboardView)) return y;
        final PopupKeysKeyboardView view = (PopupKeysKeyboardView) panel;
        final Keyboard keyboard = view.getKeyboard();
        if (keyboard == null) return y;
        final int min = view.getPaddingTop();
        final int max = min + keyboard.mOccupiedHeight - 1;
        return Math.max(min, Math.min(y, max));
    }

    /** Glissement vers la droite depuis Maj : ouvre les emojis. Renvoie true si le mouvement est absorbé. */
    private boolean handleShiftSwipeMove(final int x, final int y) {
        if (!mShiftSwipeCandidate) return false;
        final int dX = x - mStartX;
        final int dY = y - mStartY;
        final boolean right = dX >= sFleksySwipeThreshold && dX > 2 * abs(dY);
        final boolean up = -dY >= sFleksySwipeThreshold && -dY > 2 * abs(dX);
        if (right || up) {
            mShiftSwipeCandidate = false;
            sTimerProxy.cancelKeyTimersOf(this);
            final Key key = mCurrentKey;
            setReleasedKeyGraphics(key, false);
            // relâchement « en glissant » puis fin de glissement : Maj revient à son état d'avant l'appui
            sListener.onReleaseKey(KeyCode.SHIFT, true);
            sListener.onFinishSlidingInput();
            cancelTrackingForAction();
            // haut : emojis ; droite : clavier des symboles (ceux de l'appui long), ou retour aux lettres depuis les symboles
            final boolean inSymbols = mKeyboard != null && !mKeyboard.mId.getElement().isAlphabet();
            final int code = up ? KeyCode.EMOJI : (inSymbols ? KeyCode.ALPHA : KeyCode.SYMBOL);
            sListener.onCodeInput(code, Constants.NOT_A_COORDINATE, Constants.NOT_A_COORDINATE, false);
            return true;
        }
        // tant que ce n'est pas un glissement vers le haut ou la droite, Maj reste simplement appuyée
        mLastX = x;
        mLastY = y;
        return true;
    }

    /** Les gestes Fleksy partent des touches de caractères (lettres, chiffres, ponctuation),
     *  jamais de la barre d'espace, d'effacer, de Maj ou des autres touches de fonction. */
    private boolean isFleksyEligible(@Nullable final Key key) {
        if (key == null || mKeyboard == null || sInGesture) return false;
        if (key.isModifier() || isSwiper(key.getCode())) return false;
        if (!mKeyboard.mId.getElement().isAlphaOrSymbol()) return false;
        final int code = key.getCode();
        // codes > 32 : caractères imprimables (exclut espace, entrée, tabulation et les codes négatifs des touches de fonction)
        return code > Constants.CODE_SPACE || (code == KeyCode.MULTIPLE_CODE_POINTS && key.getOutputText() != null);
    }

    /** Direction du geste selon le déplacement depuis le point de départ, ou 0 si ce n'est pas (encore) un geste :
     *  mouvement trop court (plus long exigé à gauche, pour effacer) ou trop en diagonale. */
    private static int fleksyDirectionFor(final int dX, final int dY) {
        final int adX = abs(dX);
        final int adY = abs(dY);
        if (adX >= adY) {
            if (adX < FleksySwipeSettings.STRAIGHTNESS_RATIO * adY) return 0;
            if (dX > 0)
                return adX >= FleksySwipeSettings.getMinDistancePx() ? KeyboardActionListener.FLEKSY_SWIPE_RIGHT : 0;
            return adX >= FleksySwipeSettings.getMinLeftDistancePx() ? KeyboardActionListener.FLEKSY_SWIPE_LEFT : 0;
        }
        if (adY < FleksySwipeSettings.STRAIGHTNESS_RATIO * adX) return 0;
        if (adY < FleksySwipeSettings.getMinDistancePx()) return 0;
        return dY > 0 ? KeyboardActionListener.FLEKSY_SWIPE_DOWN : KeyboardActionListener.FLEKSY_SWIPE_UP;
    }

    /** true si le doigt est posé depuis plus longtemps que la durée maximale d'un glissement. */
    private boolean isFleksySwipeTooSlow() {
        return SystemClock.elapsedRealtime() - mStartTime > FleksySwipeSettings.getMaxDurationMs();
    }

    private static boolean isVerticalFleksyDirection(final int direction) {
        return direction == KeyboardActionListener.FLEKSY_SWIPE_UP || direction == KeyboardActionListener.FLEKSY_SWIPE_DOWN;
    }

    /** Le doigt a dépassé le seuil : on abandonne la frappe de la touche et on passe en mode geste. */
    private void startFleksySwipe(final int direction) {
        mFleksyDirection = direction;
        sTimerProxy.cancelKeyTimersOf(this); // pas d'appui long pendant un geste
        mIsDetectingGesture = false;
        final Key key = mCurrentKey;
        if (key != null) {
            setReleasedKeyGraphics(key, false);
            sListener.onReleaseKey(key.getCode(), false);
        }
        registerFleksyVerticalSwipe(direction);
    }

    /** Compte les doigts qui glissent verticalement, pour reconnaître le geste à deux pouces. */
    private void registerFleksyVerticalSwipe(final int direction) {
        if (!isVerticalFleksyDirection(direction)) return;
        if (direction == KeyboardActionListener.FLEKSY_SWIPE_UP) sFleksyVerticalUpCount++;
        else sFleksyVerticalDownCount++;
        if (sFleksyVerticalUpCount >= 2) sFleksyTwoFingerDirection = KeyboardActionListener.FLEKSY_SWIPE_UP;
        else if (sFleksyVerticalDownCount >= 2) sFleksyTwoFingerDirection = KeyboardActionListener.FLEKSY_SWIPE_DOWN;
    }

    /** Appelé au relâchement du doigt. Renvoie true si un geste Fleksy a été traité (la touche ne doit alors pas être tapée). */
    private boolean handleFleksySwipeOnUp(final int x, final int y) {
        if (!mFleksyEligible) return false;
        mFleksyEligible = false;
        int direction = mFleksyDirection;
        mFleksyDirection = 0;
        if (mIsTrackingForActionDisabled) return direction != 0;
        if (direction == 0) {
            // toucher lent : c'est une frappe, même si le doigt a glissé
            if (mFleksySwipeExpired || isFleksySwipeTooSlow()) return false;
            // geste très rapide : aucun événement de mouvement n'a dépassé le seuil avant le relâchement
            direction = fleksyDirectionFor(x - mStartX, y - mStartY);
            if (direction == 0) return false; // simple frappe
            registerFleksyVerticalSwipe(direction);
        }
        if (isVerticalFleksyDirection(direction) && sFleksyTwoFingerDirection != 0) {
            if (!sFleksyTwoFingerHandled) {
                sFleksyTwoFingerHandled = true;
                sListener.onFleksyTwoFingerSwipe(sFleksyTwoFingerDirection);
            }
            return true;
        }
        sListener.onFleksySwipe(direction);
        return true;
    }

    private void startKeySelectionByDraggingFinger(Key key) {
        if (!mIsInDraggingFinger) {
            // the meta lock keys stay enabled after sliding input, but should not
            // (even without sliding input they actually behave the same... this is just about the graphics)
            int code = key.getCode();
            if (key.isModifier() && code != KeyCode.CTRL_LOCK && code != KeyCode.ALT_LOCK && code != KeyCode.FN_LOCK && code != KeyCode.META_LOCK) {
                KeyboardElement element = mKeyboard.mId.getElement();
                mIsInSlidingKeyInput = !(code == KeyCode.SHIFT && (element == KeyboardElement.ALPHABET_SHIFT_LOCKED || element == KeyboardElement.DPAD));
            } else {
                mIsInSlidingKeyInput = false;
            }
        }
        mIsInDraggingFinger = true;
    }

    private void resetKeySelectionByDraggingFinger() {
        mIsInDraggingFinger = false;
        mIsInSlidingKeyInput = false;
        sDrawingProxy.showSlidingKeyInputPreview(null);
    }

    private boolean isSwiper(final int code) {
        final SettingsValues sv = Settings.getValues();
        return switch (code) {
            case Constants.CODE_SPACE -> sv.mSpaceSwipeHorizontal != KeyboardActionListener.SwipeAction.NONE
                    || sv.mSpaceSwipeVertical != KeyboardActionListener.SwipeAction.NONE;
            case KeyCode.DELETE -> sv.mDeleteSwipe > 0;
            default -> false;
        };
    }

    private void onGestureMoveEvent(final int x, final int y, final long eventTime,
            final boolean isMajorEvent, final Key key) {
        if (!mIsDetectingGesture || sInKeySwipe) {
            return;
        }
        final boolean onValidArea = mBatchInputArbiter.addMoveEventPoint(
                x, y, eventTime, isMajorEvent, this);
        // If the move event goes out from valid batch input area, cancel batch input.
        if (!onValidArea) {
            cancelBatchInput();
            return;
        }
        mGestureStrokeDrawingPoints.onMoveEvent(
                x, y, mBatchInputArbiter.getElapsedTimeSinceFirstDown(eventTime));
        // If the PopupKeysPanel is showing then do not attempt to enter gesture mode. However,
        // the gestured touch points are still being recorded in case the panel is dismissed.
        if (isShowingPopupKeysPanel()) {
            return;
        }
        if (!sInGesture && key != null && Character.isLetter(key.getCode())
                && mBatchInputArbiter.mayStartBatchInput(this)) {
            sListener.resetMetaState(); // avoid metaState getting stuck, doesn't work with gesture typing anyway
            sInGesture = true;
        }
        if (sInGesture) {
            if (key != null) {
                mBatchInputArbiter.updateBatchInput(eventTime, this);
            }
            showGestureTrail();
        }
    }

    private void onMoveEvent(final int x, final int y, final long eventTime, final MotionEvent me) {
        if (DEBUG_MOVE_EVENT) {
            printTouchEvent("onMoveEvent:", x, y, eventTime);
        }
        if (mIsTrackingForActionDisabled) {
            return;
        }

        if (sGestureEnabler.shouldHandleGesture() && me != null) {
            // Add historical points to gesture path.
            final int pointerIndex = me.findPointerIndex(mPointerId);
            final int historicalSize = me.getHistorySize();
            for (int h = 0; h < historicalSize; h++) {
                final int historicalX = (int)me.getHistoricalX(pointerIndex, h);
                final int historicalY = (int)me.getHistoricalY(pointerIndex, h);
                final long historicalTime = me.getHistoricalEventTime(h);
                onGestureMoveEvent(historicalX, historicalY, historicalTime, false, null);
            }
        }

        if (isShowingPopupKeysPanel()) {
            if (maybeSwitchPopupKey(x, y)) {
                return;
            }
            final int translatedX = clampToPopupX(mPopupKeysPanel, mPopupKeysPanel.translateX(x));
            final int translatedY = clampToPopupY(mPopupKeysPanel, mPopupKeysPanel.translateY(y));
            mPopupKeysPanel.onMoveEvent(translatedX, translatedY, mPointerId, eventTime);
            onMoveKey(x, y);
            if (mIsInSlidingKeyInput) {
                sDrawingProxy.showSlidingKeyInputPreview(this);
            }
            return;
        }
        onMoveEventInternal(x, y, eventTime);
    }

    private void processDraggingFingerInToNewKey(final Key newKey, final int x, final int y, final long eventTime) {
        // This onPress call may have changed keyboard layout. Those cases are detected
        // at {@link #setKeyboard}. In those cases, we should update key according
        // to the new keyboard layout.
        Key key = newKey;
        if (callListenerOnPressAndCheckKeyboardLayoutChange(key, 0)) {
            key = onMoveKey(x, y);
        }
        onMoveToNewKey(key, x, y);
        if (mIsTrackingForActionDisabled) {
            return;
        }
        startLongPressTimer(key);
        setPressedKeyGraphics(key, eventTime);
    }

    private void processProximateBogusDownMoveUpEventHack(final Key key, final int x, final int y,
            final long eventTime, final Key oldKey, final int lastX, final int lastY) {
        if (DEBUG_MODE) {
            final float keyDiagonal = (float)Math.hypot(
                    mKeyboard.mMostCommonKeyWidth, mKeyboard.mMostCommonKeyHeight);
            final float radiusRatio =
                    mBogusMoveEventDetector.getDistanceFromDownEvent(x, y)
                    / keyDiagonal;
            Log.w(TAG, String.format(Locale.US, "[%d] onMoveEvent:"
                    + " bogus down-move-up event (raidus=%.2f key diagonal) is "
                    + " translated to up[%d,%d,%s]/down[%d,%d,%s] events",
                    mPointerId, radiusRatio,
                    lastX, lastY, Constants.printableCode(oldKey.getCode()),
                    x, y, Constants.printableCode(key.getCode())));
        }
        onUpEventInternal(x, y, eventTime);
        onDownEventInternal(x, y, eventTime);
    }

    private void processDraggingFingerOutFromOldKey(final Key oldKey) {
        setReleasedKeyGraphics(oldKey, true);
        callListenerOnRelease(oldKey, oldKey.getCode(), true);
        startKeySelectionByDraggingFinger(oldKey);
        sTimerProxy.cancelKeyTimersOf(this);
    }

    private void dragFingerFromOldKeyToNewKey(final Key key, final int x, final int y,
            final long eventTime, final Key oldKey, final int lastX, final int lastY) {
        // The pointer has been slid in to the new key from the previous key, we must call
        // onRelease() first to notify that the previous key has been released, then call
        // onPress() to notify that the new key is being pressed.
        processDraggingFingerOutFromOldKey(oldKey);
        startRepeatKey(key);
        if (mIsAllowedDraggingFinger) {
            processDraggingFingerInToNewKey(key, x, y, eventTime);
        }
        // HACK: On some devices, quick successive proximate touches may be reported as a bogus
        // down-move-up event by touch panel firmware. This hack detects such cases and breaks
        // these events into separate up and down events.
        else if (sTypingTimeRecorder.isInFastTyping(eventTime)
                && mBogusMoveEventDetector.isCloseToActualDownEvent(x, y)) {
            processProximateBogusDownMoveUpEventHack(key, x, y, eventTime, oldKey, lastX, lastY);
        }
        // HACK: If there are currently multiple touches, register the key even if the finger
        // slides off the key. This defends against noise from some touch panels when there are
        // close multiple touches.
        // Caveat: When in chording input mode with a modifier key, we don't use this hack.
        else if (getActivePointerTrackerCount() > 1
                && !sPointerTrackerQueue.hasModifierKeyOlderThan(this)) {
            if (DEBUG_MODE) {
                Log.w(TAG, String.format(Locale.US, "[%d] onMoveEvent:"
                        + " detected sliding finger while multi touching", mPointerId));
            }
            onUpEvent(x, y, eventTime);
            cancelTrackingForAction();
            setReleasedKeyGraphics(oldKey, true);
        } else {
            if (!mIsDetectingGesture) {
                cancelTrackingForAction();
            }
            setReleasedKeyGraphics(oldKey, true);
        }
    }

    private void dragFingerOutFromOldKey(final Key oldKey, final int x, final int y) {
        // The pointer has been slid out from the previous key, we must call onRelease() to
        // notify that the previous key has been released.
        processDraggingFingerOutFromOldKey(oldKey);
        if (mIsAllowedDraggingFinger) {
            onMoveToNewKey(null, x, y);
        } else {
            if (!mIsDetectingGesture) {
                cancelTrackingForAction();
            }
        }
    }

    private boolean oneShotSwipe(KeyboardActionListener.SwipeAction swipeSetting) {
        return switch (swipeSetting) {
            case NONE, TOGGLE_NUMPAD, TOGGLE_DPAD, HIDE_KEYBOARD -> true;
            default -> false;
        };
    }

    private void onKeySwipe(final int code, final int x, final int y, final long eventTime) {
        final SettingsValues sv = Settings.getValues();
        final int fastTypingTimeout = 2 * sv.mKeyLongpressTimeout / 3;
        // we don't want keyswipes to start immediately if the user is fast-typing,
        // see https://github.com/openboard-team/openboard/issues/411
        // delete swipe is excluded because it already has a distance threshold,
        // see https://github.com/openboard-team/openboard/pull/566
        if (code != KeyCode.DELETE && SystemClock.elapsedRealtime() < mStartTime + fastTypingTimeout && sTypingTimeRecorder.isInFastTyping(eventTime))
            return;
        if (code == Constants.CODE_SPACE) {
            int dX = x - mStartX;
            int dY = y - mStartY;

            // Touchpad mode
            mTouchpadHandler.enableTouchpadMove(x, y, sListener);

            // Vertical movement
            int stepsY = dY / sPointerStep;
            if (stepsY != 0 && abs(dX) < abs(dY) && !mInHorizontalSwipe) {
                if (!mInVerticalSwipe) {
                    sTimerProxy.cancelKeyTimersOf(this);
                    mInVerticalSwipe = true;
                } else if (oneShotSwipe(sv.mSpaceSwipeVertical)) return;
                if (sListener.onVerticalSpaceSwipe(stepsY)) {
                    mStartY += stepsY * sPointerStep;
                }
                return;
            }

            // Horizontal movement
            int stepsX = dX / sPointerStep;
            if (stepsX != 0 && !mInVerticalSwipe) {
                if (!mInHorizontalSwipe) {
                    sTimerProxy.cancelKeyTimersOf(this);
                    mInHorizontalSwipe = true;
                } else if (oneShotSwipe(sv.mSpaceSwipeHorizontal)) return;
                if (sListener.onHorizontalSpaceSwipe(stepsX)) {
                    mStartX += stepsX * sPointerStep;
                }
            }
        } else if (code == KeyCode.DELETE) {
            // Delete slider
            int steps = (x - mStartX) / (sPointerStep * sv.mDeleteSwipe); // half speed for word delete
            if (steps != 0) {
                if (!mInHorizontalSwipe) {
                    sTimerProxy.cancelKeyTimersOf(this);
                    mInHorizontalSwipe = true;
                }
                mStartX += steps * sPointerStep;
                sListener.onMoveDeletePointer(steps);
            }
        }
    }

    private void onMoveEventInternal(final int x, final int y, final long eventTime) {
        final Key oldKey = mCurrentKey;

        if (handleShiftSwipeMove(x, y)) {
            return;
        }
        if (handleDeleteSwipeUp(x, y)) {
            return;
        }
        if (handleEmojiExitSwipe(x, y)) {
            return;
        }

        // Gestes Fleksy : tant que le doigt reste sous le seuil, on garde la touche de départ
        // (pas de glissement vers une touche voisine) ; au-delà, c'est un geste,
        // à condition que le seuil soit franchi assez vite (sinon le toucher reste une frappe).
        if (mFleksyEligible) {
            if (mFleksyDirection == 0 && !mFleksySwipeExpired) {
                if (isFleksySwipeTooSlow()) {
                    mFleksySwipeExpired = true;
                } else {
                    final int direction = fleksyDirectionFor(x - mStartX, y - mStartY);
                    if (direction != 0) startFleksySwipe(direction);
                }
            }
            mLastX = x;
            mLastY = y;
            return;
        }

        // todo (later): move key swipe stuff to KeyboardActionListener (and finally extend it)
        if (mKeySwipeAllowed) {
            onKeySwipe(oldKey.getCode(), x, y, eventTime);
            return;
        }

        final Key newKey = onMoveKey(x, y);
        final int lastX = mLastX;
        final int lastY = mLastY;

        if (sGestureEnabler.shouldHandleGesture()) {
            // Register move event on gesture tracker.
            onGestureMoveEvent(x, y, eventTime, true, newKey);
            if (sInGesture) {
                mCurrentKey = null;
                setReleasedKeyGraphics(oldKey, true);
                return;
            }
        }

        if (newKey != null) {
            if (oldKey != null && isMajorEnoughMoveToBeOnNewKey(x, y, eventTime, newKey)) {
                dragFingerFromOldKeyToNewKey(newKey, x, y, eventTime, oldKey, lastX, lastY);
            } else if (oldKey == null) {
                // The pointer has been slid in to the new key, but the finger was not on any keys.
                // In this case, we must call onPress() to notify that the new key is being pressed.
                processDraggingFingerInToNewKey(newKey, x, y, eventTime);
            }
        } else { // newKey == null
            if (oldKey != null && isMajorEnoughMoveToBeOnNewKey(x, y, eventTime, newKey)) {
                dragFingerOutFromOldKey(oldKey, x, y);
            }
        }
        if (mIsInSlidingKeyInput) {
            sDrawingProxy.showSlidingKeyInputPreview(this);
        }
    }

    private void onUpEvent(final int x, final int y, final long eventTime) {
        if (DEBUG_EVENT) {
            printTouchEvent("onUpEvent  :", x, y, eventTime);
        }

        sTimerProxy.cancelUpdateBatchInputTimer(this);
        if (!sInGesture) {
            if (mCurrentKey != null && mCurrentKey.isModifier()) {
                // Before processing an up event of modifier key, all pointers already being
                // tracked should be released.
                sPointerTrackerQueue.releaseAllPointersExcept(this, eventTime);
            } else {
                sPointerTrackerQueue.releaseAllPointersOlderThan(this, eventTime);
            }
        }
        onUpEventInternal(x, y, eventTime);
        endFleksySymbols(); // le symbole a été tapé : on revient aux lettres
        sPointerTrackerQueue.remove(this);
    }

    // Let this pointer tracker know that one of newer-than-this pointer trackers got an up event.
    // This pointer tracker needs to keep the key top graphics "pressed", but needs to get a
    // "virtual" up event.
    @Override
    public void onPhantomUpEvent(final long eventTime) {
        if (DEBUG_EVENT) {
            printTouchEvent("onPhntEvent:", mLastX, mLastY, eventTime);
        }
        onUpEventInternal(mLastX, mLastY, eventTime);
        endFleksySymbols();
        cancelTrackingForAction();
    }

    private void onUpEventInternal(final int x, final int y, final long eventTime) {
        sTimerProxy.cancelKeyTimersOf(this);
        final boolean isInDraggingFinger = mIsInDraggingFinger;
        final boolean isInSlidingKeyInput = mIsInSlidingKeyInput;
        resetKeySelectionByDraggingFinger();
        mIsDetectingGesture = false;
        final Key currentKey = mCurrentKey;
        mCurrentKey = null;
        final int currentRepeatingKeyCode = mCurrentRepeatingKeyCode;
        mCurrentRepeatingKeyCode = Constants.NOT_A_CODE;
        // Release the last pressed key.
        setReleasedKeyGraphics(currentKey, true);

        if (mInHorizontalSwipe && currentKey.getCode() == KeyCode.DELETE) {
            sListener.onUpWithDeletePointerActive();
        }

        if (isShowingPopupKeysPanel()) {
            if (!mIsTrackingForActionDisabled) {
                // For KeyCode.TOGGLE_FLOATING_KEYBOARD, mPopupKeysPanel.onUpEvent will trigger a cancel MoveEvent, which will result
                // in PointerTrackerQueue.releaseAllPointersOlderThan, which calls onUpEventInternal, thus dispatching the key twice.
                // To prevent the duplicate input, we set mPopupKeysPanel null before calling onUpEvent, so isShowingPopupKeysPanel returns false
                PopupKeysPanel panel = mPopupKeysPanel;
                mPopupKeysPanel = null;
                int translatedX = clampToPopupX(panel, panel.translateX(x));
                int translatedY = clampToPopupY(panel, panel.translateY(y));
                panel.onUpEvent(translatedX, translatedY, mPointerId, eventTime);
                panel.dismissPopupKeysPanel();
            }
            dismissPopupKeysPanel();
            if (isInSlidingKeyInput)
                callListenerOnFinishSlidingInput();
            return;
        }

        if (handleFleksySwipeOnUp(x, y)) {
            return;
        }

        if (mKeySwipeAllowed) {
            mKeySwipeAllowed = false;
            sInKeySwipe = false;

            // Touchpad mode
            mTouchpadHandler.disableTouchpadMode();

            if (mInHorizontalSwipe || mInVerticalSwipe) {
                mInHorizontalSwipe = false;
                mInVerticalSwipe = false;
                sListener.onEndSpaceSwipe();
                return;
            }
        }

        if (sInGesture) {
            if (currentKey != null) {
                callListenerOnRelease(currentKey, currentKey.getCode(), true);
            }
            if (mBatchInputArbiter.mayEndBatchInput(
                    eventTime, getActivePointerTrackerCount(), this)) {
                sInGesture = false;
            }
            showGestureTrail();
            return;
        }

        if (mIsTrackingForActionDisabled) {
            return;
        }
        if (currentKey != null && currentKey.isRepeatable()
                && (currentKey.getCode() == currentRepeatingKeyCode) && !isInDraggingFinger) {
            return;
        }
        detectAndSendKey(currentKey, mKeyX, mKeyY, eventTime);
        if (isInSlidingKeyInput) {
            callListenerOnFinishSlidingInput();
        }
    }

    @Override
    public void cancelTrackingForAction() {
        if (isShowingPopupKeysPanel()) {
            return;
        }
        mIsTrackingForActionDisabled = true;
    }

    public boolean isInOperation() {
        return !mIsTrackingForActionDisabled;
    }

    public void onLongPressed() {
        sTimerProxy.cancelLongPressTimersOf(this);
        if (mFleksyDirection != 0) return; // un geste Fleksy est en cours : pas d'appui long
        final boolean wasFleksyEligible = mFleksyEligible;
        mFleksyEligible = false;
        // 2e temps : doigt immobile depuis l'apparition des symboles -> lettres spéciales de la lettre d'origine
        if (mFleksyLongPressStage == 1 && !isShowingPopupKeysPanel()
                && abs(mLastX - mFleksyStageX) < sFleksyStillSlop && abs(mLastY - mFleksyStageY) < sFleksyStillSlop
                && mFleksyLongPressKey != null && mFleksyLongPressKey.getPopupKeys() != null) {
            showFleksyAccents();
            return;
        }
        // 1er temps : appui long sur une lettre -> tout le clavier passe en symboles
        if (mFleksyLongPressStage == 0 && wasFleksyEligible && !isShowingPopupKeysPanel()) {
            final Key letter = getKey();
            if (letter != null && mKeyboard != null && mKeyboard.mId.getElement().isAlphabet()) {
                startFleksySymbols(letter);
                return;
            }
        }
        if (isShowingPopupKeysPanel()) {
            return;
        }
        final Key key = getKey();
        if (key == null) {
            return;
        }
        final int code = key.getCode();
        sListener.onLongPressKey(code);
        if (key.hasNoPanelAutoPopupKey()) {
            cancelKeyTracking();
            final int popupKeyCode = key.getPopupKeys()[0].mCode;
            sListener.onPressKey(popupKeyCode, 0, 1, HapticEvent.NO_HAPTICS);
            sListener.onCodeInput(popupKeyCode, Constants.NOT_A_COORDINATE, Constants.NOT_A_COORDINATE, false);
            sListener.onReleaseKey(popupKeyCode, false);
            return;
        }
        if (code == KeyCode.LANGUAGE_SWITCH
                || (code == Constants.CODE_SPACE && key.getPopupKeys() == null && Settings.getValues().mSpaceForLangChange)
        ) {
            // Long pressing the space key invokes IME switcher dialog.
            if (sListener.onCustomRequest(KeyboardActionListener.CustomAction.SHOW_INPUT_METHOD_PICKER)) {
                cancelKeyTracking();
                sListener.onReleaseKey(code, false);
                return;
            }
        }
        if (code == KeyCode.SYMBOL_ALPHA) {
            sListener.onLongPressAlphaSymbolForNumpad();
            return;
        }

        setReleasedKeyGraphics(key, false);
        final PopupKeysPanel popupKeysPanel = sDrawingProxy.showPopupKeysKeyboard(key, this);
        if (popupKeysPanel == null) {
            return;
        }
        final int translatedX = popupKeysPanel.translateX(mLastX);
        final int translatedY = popupKeysPanel.translateY(mLastY);
        popupKeysPanel.onDownEvent(translatedX, translatedY, mPointerId, SystemClock.uptimeMillis());
        mPopupKeysPanel = popupKeysPanel;
        mPopupSourceKey = isFleksyEligible(key) ? key : null;
        if (mKeySwipeAllowed) {
            mKeySwipeAllowed = false;
            sInKeySwipe = false;
        }
    }

    private void cancelKeyTracking() {
        resetKeySelectionByDraggingFinger();
        cancelTrackingForAction();
        setReleasedKeyGraphics(mCurrentKey, true);
        sPointerTrackerQueue.remove(this);
    }

    private void onCancelEvent(final int x, final int y, final long eventTime) {
        if (DEBUG_EVENT) {
            printTouchEvent("onCancelEvt:", x, y, eventTime);
        }

        cancelBatchInput();
        cancelAllPointerTrackers();
        sPointerTrackerQueue.releaseAllPointers(eventTime);
        onCancelEventInternal();
    }

    private void onCancelEventInternal() {
        endFleksySymbols();
        mShiftSwipeCandidate = false;
        mDeleteSwipeCandidate = false;
        mEmojiExitSwipeCandidate = false;
        mPopupSourceKey = null;
        mFleksyEligible = false;
        mFleksyDirection = 0;
        mFleksySwipeExpired = false;
        sTimerProxy.cancelKeyTimersOf(this);
        setReleasedKeyGraphics(mCurrentKey, true);
        resetKeySelectionByDraggingFinger();
        dismissPopupKeysPanel();
    }

    private boolean isMajorEnoughMoveToBeOnNewKey(final int x, final int y, final long eventTime,
            final Key newKey) {
        final Key curKey = mCurrentKey;
        if (newKey == curKey) {
            return false;
        }
        if (curKey == null /* && newKey != null */) {
            return true;
        }
        // Here curKey points to the different key from newKey.
        final int keyHysteresisDistanceSquared = mKeyDetector.getKeyHysteresisDistanceSquared(mIsInSlidingKeyInput);
        final int distanceFromKeyEdgeSquared = curKey.squaredDistanceToEdge(x, y);
        if (distanceFromKeyEdgeSquared >= keyHysteresisDistanceSquared) {
            if (DEBUG_MODE) {
                final float distanceToEdgeRatio = (float)Math.sqrt(distanceFromKeyEdgeSquared) / mKeyboard.mMostCommonKeyWidth;
                Log.d(TAG, String.format(Locale.US, "[%d] isMajorEnoughMoveToBeOnNewKey:"
                        +" %.2f key width from key edge", mPointerId, distanceToEdgeRatio));
            }
            return true;
        }
        if (!mIsAllowedDraggingFinger && sTypingTimeRecorder.isInFastTyping(eventTime)
                && mBogusMoveEventDetector.hasTraveledLongDistance(x, y)) {
            if (DEBUG_MODE) {
                final float keyDiagonal = (float)Math.hypot(mKeyboard.mMostCommonKeyWidth, mKeyboard.mMostCommonKeyHeight);
                final float lengthFromDownRatio = mBogusMoveEventDetector.getAccumulatedDistanceFromDownKey() / keyDiagonal;
                Log.d(TAG, String.format(Locale.US, "[%d] isMajorEnoughMoveToBeOnNewKey:"
                        + " %.2f key diagonal from virtual down point", mPointerId, lengthFromDownRatio));
            }
            return true;
        }
        return false;
    }

    private void startLongPressTimer(Key key) {
        // Note that we need to cancel all active long press shift and symbol key timers if
        // any whenever we start a new long press timer for both non-shift and shift keys.
        sTimerProxy.cancelLongPressShiftKeyTimer();
        sTimerProxy.cancelLongPressAlphaSymbolKeyTimer();
        if (sInGesture) return;
        if (key == null) return;
        if (!key.isLongPressEnabled()) return;
        // Caveat: Please note that isLongPressEnabled() can be true even if the current key
        // doesn't have its popup keys. (e.g. spacebar, globe key) If we are in the dragging finger
        // mode, we will disable long press timer of such key.
        // We always need to start the long press timer if the key has its popup keys regardless of
        // whether or not we are in the dragging finger mode.
        int code = key.getCode();
        if (mIsInDraggingFinger && (code == KeyCode.SHIFT || key.getPopupKeys() == null)) return;
        if (code == KeyCode.SHIFT && sIsShiftLongPressSuppressed) {
            sIsShiftLongPressSuppressed = false;
            return;
        }
        if (code == KeyCode.SYMBOL_ALPHA
            && (!Settings.getValues().mLongPressSymbolsForNumpad
                || mKeyboard.mId.getElement() != KeyboardElement.SYMBOLS
            )
        ) {
            return;
        }

        int delay = getLongPressTimeout(code);
        if (delay <= 0) return;
        sTimerProxy.startLongPressTimerOf(this, delay);
    }

    private int getLongPressTimeout(int code) {
        int longpressTimeout = Settings.getValues().mKeyLongpressTimeout;
        return switch (code) {
            case Constants.CODE_SPACE, KeyCode.SHIFT, KeyCode.SYMBOL_ALPHA
                // We use slightly longer timeout for space, shift-lock, and the numpad long-press.
                -> longpressTimeout * 3 / 2
            ;
            default -> mIsInSlidingKeyInput
                // We use longer timeout for sliding finger input started from a modifier key.
                ? longpressTimeout * 3
                : longpressTimeout
            ;
        };
    }

    private boolean isClearlyInsideKey(final Key key, final int x, final int y) {
        // less than 15% of width from edge
        return x > key.getX() + key.getWidth() * 0.15 && x < key.getX() + key.getWidth() * 0.85
                && y > key.getY() + key.getHeight() * 0.15 && y < key.getY() + key.getHeight() * 0.85;
    }

    private void detectAndSendKey(final Key key, final int x, final int y, final long eventTime) {
        if (key == null) {
            callListenerOnCancelInput();
            return;
        }

        final int code = key.getCode();
        callListenerOnCodeInput(key, code, x, y, eventTime, false);
        callListenerOnRelease(key, code, false);
    }

    private void startRepeatKey(final Key key) {
        if (sInGesture) return;
        if (key == null) return;
        if (!key.isRepeatable()) return;
        // Don't start key repeat when we are in the dragging finger mode.
        if (mIsInDraggingFinger) return;
        final int startRepeatCount = 1;
        startKeyRepeatTimer(startRepeatCount);
    }

    public void onKeyRepeat(final int code, final int repeatCount) {
        final Key key = getKey();
        if (key == null || key.getCode() != code) {
            mCurrentRepeatingKeyCode = Constants.NOT_A_CODE;
            return;
        }
        mCurrentRepeatingKeyCode = code;
        mDeleteSwipeCandidate = false; // effacement en cours : plus de retour à la ligne par glissement
        if (mKeySwipeAllowed) {
            mKeySwipeAllowed = false;
            sInKeySwipe = false;
        }
        mIsDetectingGesture = false;
        final int nextRepeatCount = repeatCount + 1;
        startKeyRepeatTimer(nextRepeatCount);
        callListenerOnPressAndCheckKeyboardLayoutChange(key, repeatCount);
        callListenerOnCodeInput(key, code, mKeyX, mKeyY, SystemClock.uptimeMillis(), true);
    }

    private void startKeyRepeatTimer(final int repeatCount) {
        final int delay = (repeatCount == 1) ? sParams.mKeyRepeatStartTimeout : sParams.mKeyRepeatInterval;
        sTimerProxy.startKeyRepeatTimerOf(this, repeatCount, delay);
    }

    private void printTouchEvent(final String title, final int x, final int y,
            final long eventTime) {
        final Key key = mKeyDetector.detectHitKey(x, y);
        final String code = (key == null ? "none" : Constants.printableCode(key.getCode()));
        Log.d(TAG, String.format(Locale.US, "[%d]%s%s %4d %4d %5d %s", mPointerId,
                (mIsTrackingForActionDisabled ? "-" : " "), title, x, y, eventTime, code));
    }
}
