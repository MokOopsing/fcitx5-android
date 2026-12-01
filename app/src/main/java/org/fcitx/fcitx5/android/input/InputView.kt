/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2025 Fcitx5 for Android Contributors
 */

package org.fcitx.fcitx5.android.input

import android.annotation.SuppressLint
import android.content.res.Configuration
import android.graphics.Point
import android.graphics.Rect
import android.os.Build
import android.view.RoundedCorner
import android.view.View
import android.view.WindowInsets
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InlineSuggestionsResponse
import android.widget.ImageView
import androidx.annotation.Keep
import androidx.annotation.RequiresApi
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.constraintlayout.widget.Guideline
import androidx.core.view.updateLayoutParams
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.core.CapabilityFlags
import org.fcitx.fcitx5.android.core.FcitxEvent
import org.fcitx.fcitx5.android.daemon.FcitxConnection
import org.fcitx.fcitx5.android.daemon.launchOnReady
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.data.prefs.ManagedPreference
import org.fcitx.fcitx5.android.data.prefs.ManagedPreferenceProvider
import org.fcitx.fcitx5.android.data.theme.Theme
import org.fcitx.fcitx5.android.data.theme.ThemeManager
import org.fcitx.fcitx5.android.input.bar.KawaiiBarComponent
import org.fcitx.fcitx5.android.input.bar.ui.ToolButton
import org.fcitx.fcitx5.android.input.broadcast.InputBroadcaster
import org.fcitx.fcitx5.android.input.broadcast.PreeditEmptyStateComponent
import org.fcitx.fcitx5.android.input.broadcast.PunctuationComponent
import org.fcitx.fcitx5.android.input.broadcast.ReturnKeyDrawableComponent
import org.fcitx.fcitx5.android.input.candidates.horizontal.HorizontalCandidateComponent
import org.fcitx.fcitx5.android.input.clipboard.ClipboardWindow
import org.fcitx.fcitx5.android.input.keyboard.CommonKeyActionListener
import org.fcitx.fcitx5.android.input.keyboard.CustomGestureView
import org.fcitx.fcitx5.android.input.keyboard.CustomGestureView.GestureType
import org.fcitx.fcitx5.android.input.keyboard.KeyAction
import org.fcitx.fcitx5.android.input.keyboard.KeyActionListener
import org.fcitx.fcitx5.android.input.keyboard.KeyboardHeightPercentBase.DisplayMetrics
import org.fcitx.fcitx5.android.input.keyboard.KeyboardHeightPercentBase.RealSize
import org.fcitx.fcitx5.android.input.keyboard.KeyboardWindow
import org.fcitx.fcitx5.android.input.keyboard.LANDSCAPE_SPLIT_GAP_DP
import org.fcitx.fcitx5.android.input.keyboard.TextKeyboard
import org.fcitx.fcitx5.android.input.picker.PickerWindow
import org.fcitx.fcitx5.android.input.picker.emojiPicker
import org.fcitx.fcitx5.android.input.picker.emoticonPicker
import org.fcitx.fcitx5.android.input.picker.symbolPicker
import org.fcitx.fcitx5.android.input.popup.PopupAction
import org.fcitx.fcitx5.android.input.popup.PopupComponent
import org.fcitx.fcitx5.android.input.preedit.PreeditComponent
import org.fcitx.fcitx5.android.input.wm.InputWindowManager
import org.fcitx.fcitx5.android.utils.unset
import org.fcitx.fcitx5.android.utils.windowManager
import org.mechdancer.dependency.DynamicScope
import org.mechdancer.dependency.manager.wrapToUniqueComponent
import org.mechdancer.dependency.plusAssign
import splitties.dimensions.dp
import splitties.views.dsl.constraintlayout.above
import splitties.views.dsl.constraintlayout.below
import splitties.views.dsl.constraintlayout.bottomOfParent
import splitties.views.dsl.constraintlayout.centerHorizontally
import splitties.views.dsl.constraintlayout.centerVertically
import splitties.views.dsl.constraintlayout.constraintLayout
import splitties.views.dsl.constraintlayout.endOfParent
import splitties.views.dsl.constraintlayout.endToStartOf
import splitties.views.dsl.constraintlayout.lParams
import splitties.views.dsl.constraintlayout.leftOfParent
import splitties.views.dsl.constraintlayout.rightOfParent
import splitties.views.dsl.constraintlayout.startOfParent
import splitties.views.dsl.constraintlayout.startToEndOf
import splitties.views.dsl.constraintlayout.topOfParent
import splitties.views.dsl.core.add
import splitties.views.dsl.core.imageView
import splitties.views.dsl.core.matchParent
import splitties.views.dsl.core.view
import splitties.views.dsl.core.wrapContent
import splitties.views.imageDrawable
import timber.log.Timber
import kotlin.math.max

@SuppressLint("ViewConstructor")
class InputView(
    service: FcitxInputMethodService,
    fcitx: FcitxConnection,
    theme: Theme
) : BaseInputView(service, fcitx, theme) {

    private val keyBorder by ThemeManager.prefs.keyBorder

    private val customBackground = imageView {
        scaleType = ImageView.ScaleType.CENTER_CROP
    }

    private val placeholderOnClickListener = OnClickListener { }

    // use clickable view as padding, so MotionEvent can be split to padding view and keyboard view
    private val leftPaddingSpace = view(::View) {
        setOnClickListener(placeholderOnClickListener)
    }
    private val rightPaddingSpace = view(::View) {
        setOnClickListener(placeholderOnClickListener)
    }
    private val bottomPaddingSpace = view(::View) {
        // height as keyboardBottomPadding
        // bottomMargin as WindowInsets (Navigation Bar) offset
        setOnClickListener(placeholderOnClickListener)
    }

    private val scope = DynamicScope()
    private val broadcaster = InputBroadcaster()
    private val popup = PopupComponent()
    private val punctuation = PunctuationComponent()
    private val returnKeyDrawable = ReturnKeyDrawableComponent()
    private val preeditEmptyState = PreeditEmptyStateComponent()
    private val preedit = PreeditComponent()
    private val commonKeyActionListener = CommonKeyActionListener()
    private val windowManager = InputWindowManager()
    private val kawaiiBar = KawaiiBarComponent()
    private val horizontalCandidate = HorizontalCandidateComponent()
    private val keyboardWindow = KeyboardWindow()
    private var splitPanelOnEnd = false

    private val splitGuideline = Guideline(service).apply {
        id = View.generateViewId()
    }

    private val sideSwitchButton by lazy {
        ToolButton(context, R.drawable.ic_baseline_arrow_forward_24, theme, iconSizeDp = 32).apply {
            contentDescription = context.getString(R.string.switch_panel_side)
            visibility = GONE
            setOnClickListener {
                splitPanelOnEnd = !splitPanelOnEnd
                updateLandscapePanelLayout()
            }
        }
    }
    private val symbolPicker = symbolPicker()
    private val emojiPicker = emojiPicker()
    private val emoticonPicker = emoticonPicker()

    /**
     * Work that belongs to this view: a child of the service's scope, cancelled when this view is
     * detached -- replaced by a new one after a theme or layout setting change -- rather than
     * left running, holding on to this view's components, until the service is destroyed.
     * Declared as exactly [CoroutineScope]: that is the type `imeScope()` finds it by.
     */
    private val viewScope: CoroutineScope = CoroutineScope(
        service.lifecycleScope.coroutineContext.let { it + SupervisorJob(it[Job]) }
    )

    private fun setupScope() {
        scope += this@InputView.wrapToUniqueComponent()
        scope += service.wrapToUniqueComponent()
        scope += viewScope.wrapToUniqueComponent()
        scope += fcitx.wrapToUniqueComponent()
        scope += theme.wrapToUniqueComponent()
        scope += themedContext.wrapToUniqueComponent()
        scope += broadcaster
        scope += popup
        scope += punctuation
        scope += returnKeyDrawable
        scope += preeditEmptyState
        scope += preedit
        scope += commonKeyActionListener
        scope += windowManager
        scope += kawaiiBar
        scope += horizontalCandidate
        broadcaster.onScopeSetupFinished(scope)
    }

    private val keyboardPrefs = AppPrefs.getInstance().keyboard
    private val showLangSwitchKey = keyboardPrefs.showLangSwitchKey

    private val focusChangeResetKeyboard by keyboardPrefs.focusChangeResetKeyboard

    private fun View.boundsInWindow(): Rect {
        val location = IntArray(2)
        getLocationInWindow(location)
        return Rect(location[0], location[1], location[0] + width, location[1] + height)
    }

    private val languageButton by lazy {
        ToolButton(context, R.drawable.ic_baseline_language_24, theme, iconSizeDp = 32).apply {
            id = R.id.button_lang
            contentDescription = context.getString(R.string.a11y_key_switch_language)
            visibility = if (showLangSwitchKey.getValue()) VISIBLE else GONE
            longPressEnabled = true
            swipeEnabled = true
            suppressClickAfterUnconsumedLongPress = true
            setOnClickListener {
                if (keyboardWindow.isMainKeyboardShown()) {
                    switchLanguage()
                } else {
                    keyboardWindow.returnToMainKeyboard {}
                }
            }
            var schemaMenuLongPress = false
            onGestureListener = CustomGestureView.OnGestureListener { view, event ->
                when (event.type) {
                    GestureType.Move -> {
                        if (!schemaMenuLongPress) return@OnGestureListener false
                        val action = PopupAction.ChangeFocusAction(view.id, event.x, event.y)
                        popup.listener.onPopupAction(action)
                        action.outResult
                    }
                    GestureType.Up -> {
                        if (!schemaMenuLongPress) return@OnGestureListener false
                        schemaMenuLongPress = false
                        if (event.cancelled) {
                            popup.listener.onPopupAction(PopupAction.DismissAction(view.id))
                        } else {
                            val action = PopupAction.TriggerAction(view.id)
                            popup.listener.onPopupAction(action)
                            action.outAction?.let {
                                commonKeyActionListener.listener.onKeyAction(
                                    it,
                                    KeyActionListener.Source.Popup
                                )
                                popup.listener.onPopupAction(PopupAction.DismissAction(view.id))
                            }
                        }
                        true
                    }
                    GestureType.Down -> {
                        schemaMenuLongPress = false
                        false
                    }
                }
            }
            setOnLongClickListener { view ->
                schemaMenuLongPress = true
                popup.listener.onPopupAction(
                    PopupAction.ShowRimeSchemaMenuAction(view.id, view.boundsInWindow())
                )
                false
            }
        }
    }

    private fun switchLanguage() {
        commonKeyActionListener.listener.onKeyAction(
            KeyAction.LangSwitchAction,
            KeyActionListener.Source.Keyboard
        )
    }

    private val clipboardButton by lazy {
        ToolButton(context, R.drawable.ic_clipboard, theme, iconSizeDp = 32).apply {
            contentDescription = context.getString(R.string.clipboard)
            setOnClickListener { keyboardWindow.toggleClipboard() }
        }
    }

    private val globalBottomBar by lazy {
        constraintLayout {
            add(languageButton, lParams(dp(48), dp(48)) {
                leftOfParent()
                centerVertically()
            })
            add(clipboardButton, lParams(dp(48), dp(48)) {
                rightOfParent()
                centerVertically()
            })
        }
    }

    private var bottomLeftCornerRadius = 0
    private var bottomRightCornerRadius = 0

    @Keep
    private val showLangSwitchKeyListener = ManagedPreference.OnChangeListener<Boolean> { _, visible ->
        languageButton.visibility = if (visible) VISIBLE else GONE
    }

    private val keyboardHeightPercent = keyboardPrefs.keyboardHeightPercent
    private val keyboardHeightPercentLandscape = keyboardPrefs.keyboardHeightPercentLandscape
    private val keyboardSidePadding = keyboardPrefs.keyboardSidePadding
    private val keyboardSidePaddingLandscape = keyboardPrefs.keyboardSidePaddingLandscape
    private val keyboardBottomPadding = keyboardPrefs.keyboardBottomPadding
    private val keyboardBottomPaddingLandscape = keyboardPrefs.keyboardBottomPaddingLandscape

    private val advancedPrefs = AppPrefs.getInstance().advanced
    private val keyboardHeightPercentBase = advancedPrefs.keyboardHeightPercentBase

    private val keyboardSizePrefs = listOf(
        keyboardHeightPercent,
        keyboardHeightPercentLandscape,
        keyboardSidePadding,
        keyboardSidePaddingLandscape,
        keyboardBottomPadding,
        keyboardBottomPaddingLandscape,
        keyboardHeightPercentBase,
    )

    private val keyboardHeightPx: Int
        get() {
            val baseType = keyboardHeightPercentBase.getValue()
            val base = when (baseType) {
                DisplayMetrics -> resources.displayMetrics.heightPixels
                RealSize -> Point().also {
                    @Suppress("DEPRECATION")
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        context.display
                    } else {
                        context.windowManager.defaultDisplay
                    }.getRealSize(it)
                }.y
            }
            val percent = when (resources.configuration.orientation) {
                Configuration.ORIENTATION_LANDSCAPE -> keyboardHeightPercentLandscape
                else -> keyboardHeightPercent
            }.getValue()
            Timber.d("keyboardHeightPx get(): baseType=${baseType}, base=${base}, percent=${percent}")
            return base * percent / 100
        }

    private val keyboardSidePaddingPx: Int
        get() {
            val value = when (resources.configuration.orientation) {
                Configuration.ORIENTATION_LANDSCAPE -> keyboardSidePaddingLandscape
                else -> keyboardSidePadding
            }.getValue()
            return dp(value)
        }

    private val keyboardBottomPaddingPx: Int
        get() {
            val value = when (resources.configuration.orientation) {
                Configuration.ORIENTATION_LANDSCAPE -> keyboardBottomPaddingLandscape
                else -> keyboardBottomPadding
            }.getValue()
            return dp(value)
        }

    @Keep
    private val onKeyboardSizeChangeListener = ManagedPreferenceProvider.OnChangeListener { key ->
        if (keyboardSizePrefs.any { it.key == key }) {
            updateKeyboardSize()
        }
    }

    val keyboardView: View

    init {
        // MUST call before any operation
        setupScope()

        // restore punctuation mapping in case of InputView recreation
        fcitx.launchOnReady {
            punctuation.updatePunctuationMapping(it.statusAreaActionsCached)
        }

        // make sure KeyboardWindow's view has been created before it receives any broadcast
        windowManager.addEssentialWindow(keyboardWindow, createView = true)
        windowManager.addEssentialWindow(symbolPicker)
        windowManager.addEssentialWindow(emojiPicker)
        windowManager.addEssentialWindow(emoticonPicker)
        // show KeyboardWindow by default
        windowManager.attachWindow(KeyboardWindow)

        broadcaster.onImeUpdate(fcitx.runImmediately { inputMethodEntryCached })

        customBackground.imageDrawable = theme.backgroundDrawable(keyBorder)

        keyboardView = constraintLayout {
            // allow MotionEvent to be delivered to keyboard while pressing on padding views.
            // although it should be default for apps targeting Honeycomb (3.0, API 11) and higher,
            // but it's not the case on some devices ... just set it here
            isMotionEventSplittingEnabled = true
            add(splitGuideline, ConstraintLayout.LayoutParams(0, 0).apply {
                orientation = ConstraintLayout.LayoutParams.VERTICAL
                guidePercent = 0.5f
            })
            add(customBackground, lParams {
                centerVertically()
                centerHorizontally()
            })
            add(kawaiiBar.view, lParams(0, dp(KawaiiBarComponent.HEIGHT)) {
                topOfParent()
                startOfParent()
                endOfParent()
            })
            add(leftPaddingSpace, lParams {
                below(kawaiiBar.view)
                startOfParent()
                bottomOfParent()
            })
            add(rightPaddingSpace, lParams {
                below(kawaiiBar.view)
                endOfParent()
                bottomOfParent()
            })
            add(windowManager.view, lParams {
                below(kawaiiBar.view)
                above(globalBottomBar)
            })
            add(sideSwitchButton, lParams {
                below(kawaiiBar.view)
                above(globalBottomBar)
            })
            add(globalBottomBar, lParams(matchParent, dp(48)) {
                above(bottomPaddingSpace)
                centerHorizontally()
            })
            add(bottomPaddingSpace, lParams {
                startToEndOf(leftPaddingSpace)
                endToStartOf(rightPaddingSpace)
                bottomOfParent()
            })
        }

        updateKeyboardSize()

        add(preedit.ui.root, lParams(matchParent, wrapContent) {
            above(keyboardView)
            centerHorizontally()
        })
        add(keyboardView, lParams(matchParent, wrapContent) {
            centerHorizontally()
            bottomOfParent()
        })
        windowManager.onActiveWindowChanged = ::updateLandscapePanelLayout
        add(popup.root, lParams(matchParent, matchParent) {
            centerVertically()
            centerHorizontally()
        })

        keyboardPrefs.registerOnChangeListener(onKeyboardSizeChangeListener)
        showLangSwitchKey.registerOnChangeListener(showLangSwitchKeyListener)
        advancedPrefs.registerOnChangeListener(onKeyboardSizeChangeListener)
    }

    private fun updateKeyboardSize() {
        windowManager.view.updateLayoutParams {
            height = max(0, keyboardHeightPx - dp(48))
        }
        bottomPaddingSpace.updateLayoutParams {
            height = keyboardBottomPaddingPx
        }
        val sidePadding = keyboardSidePaddingPx
        updateSidePaddingSpaces(sidePadding)
        preedit.ui.root.setPadding(sidePadding, 0, sidePadding, 0)
        updateBottomBarPadding(sidePadding)
        updateLandscapePanelLayout()
    }

    private fun sideColumnWidths(sidePadding: Int): Pair<Int, Int> {
        if (resources.configuration.orientation != Configuration.ORIENTATION_LANDSCAPE) {
            return sidePadding to sidePadding
        }
        val fallbackInset = dp(12)
        val extraInset = dp(4)
        val minimumWidth = dp(48)
        val leftSafeInset = max(fallbackInset, bottomLeftCornerRadius + extraInset)
        val rightSafeInset = max(fallbackInset, bottomRightCornerRadius + extraInset)
        return max(minimumWidth, max(sidePadding, leftSafeInset)) to
                max(minimumWidth, max(sidePadding, rightSafeInset))
    }

    private fun updateSidePaddingSpaces(sidePadding: Int) {
        val (leftWidth, rightWidth) = sideColumnWidths(sidePadding)
        val startWidth = if (layoutDirection == LAYOUT_DIRECTION_LTR) leftWidth else rightWidth
        val endWidth = if (layoutDirection == LAYOUT_DIRECTION_LTR) rightWidth else leftWidth
        leftPaddingSpace.visibility = if (startWidth == 0) GONE else VISIBLE
        rightPaddingSpace.visibility = if (endWidth == 0) GONE else VISIBLE
        leftPaddingSpace.updateLayoutParams {
            width = startWidth
        }
        rightPaddingSpace.updateLayoutParams {
            width = endWidth
        }
    }

    private fun updateLandscapePanelLayout() {
        val inlineBottomBar = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val sidePadding = keyboardSidePaddingPx
        val (leftColumnWidth, rightColumnWidth) = sideColumnWidths(sidePadding)
        val physicalLeftColumnWidth =
            if (layoutDirection == LAYOUT_DIRECTION_LTR) leftColumnWidth else rightColumnWidth
        val physicalRightColumnWidth =
            if (layoutDirection == LAYOUT_DIRECTION_LTR) rightColumnWidth else leftColumnWidth

        windowManager.view.updateLayoutParams<LayoutParams> {
            bottomToTop = if (inlineBottomBar) bottomPaddingSpace.id else globalBottomBar.id
        }

        val split = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE &&
                (windowManager.isShowing(ClipboardWindow::class.java) ||
                        windowManager.isShowing(PickerWindow::class.java) ||
                        (windowManager.isShowing(KeyboardWindow::class.java) &&
                                keyboardWindow.isNumberKeyboardShown()))

        if (split) {
            val metrics = resources.displayMetrics
            val viewWidth = keyboardView.width.takeIf { it > 0 } ?: metrics.widthPixels
            val portraitWidth = viewWidth.toLong() * metrics.heightPixels / metrics.widthPixels
            val portraitSidePadding = dp(keyboardSidePadding.getValue())
            val panelWidth = (portraitWidth - 2L * portraitSidePadding).coerceAtLeast(0).toInt()
            val gap = dp(LANDSCAPE_SPLIT_GAP_DP) / 2
            val panelOnPhysicalLeft = splitPanelOnEnd == (layoutDirection == LAYOUT_DIRECTION_RTL)
            val guidelinePosition = (if (panelOnPhysicalLeft) {
                panelWidth + physicalLeftColumnWidth + gap
            } else {
                viewWidth - panelWidth - physicalRightColumnWidth - gap
            }).coerceIn(0, viewWidth)
            splitGuideline.updateLayoutParams<ConstraintLayout.LayoutParams> {
                guidePercent = -1f
                guideBegin = guidelinePosition
            }
            updatePanelPaneConstraints(windowManager.view, splitPanelOnEnd)
            updatePanelPaneConstraints(sideSwitchButton, !splitPanelOnEnd)
            updateBarPaneConstraints(splitPanelOnEnd)
            sideSwitchButton.visibility = VISIBLE
            val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
            val pointsRight = splitPanelOnEnd == rtl
            sideSwitchButton.setIcon(
                if (pointsRight) R.drawable.ic_baseline_arrow_forward_24
                else R.drawable.ic_baseline_arrow_back_24
            )
        } else {
            windowManager.view.updateLayoutParams<LayoutParams> {
                clearHorizontalConstraints()
                if (inlineBottomBar || sidePadding > 0) {
                    startToEndOf(leftPaddingSpace)
                    endToStartOf(rightPaddingSpace)
                } else {
                    startOfParent()
                    endOfParent()
                }
            }
            sideSwitchButton.visibility = GONE
            sideSwitchButton.updateLayoutParams<LayoutParams> {
                clearHorizontalConstraints()
                startOfParent()
                endOfParent()
            }
            kawaiiBar.view.updateLayoutParams<LayoutParams> {
                clearHorizontalConstraints()
                if (inlineBottomBar) {
                    startToEndOf(leftPaddingSpace)
                    endToStartOf(rightPaddingSpace)
                } else {
                    startOfParent()
                    endOfParent()
                }
            }
        }

        val panelOnPhysicalLeft = splitPanelOnEnd == (layoutDirection == LAYOUT_DIRECTION_RTL)
        val barPadding = if (inlineBottomBar) 0 else sidePadding
        kawaiiBar.view.setPadding(
            if (!split || panelOnPhysicalLeft) barPadding else 0,
            0,
            if (!split || !panelOnPhysicalLeft) barPadding else 0,
            0
        )
    }

    private fun updatePanelPaneConstraints(view: View, onEnd: Boolean) {
        val gap = dp(LANDSCAPE_SPLIT_GAP_DP) / 2
        view.updateLayoutParams<LayoutParams> {
            clearHorizontalConstraints()
            if (onEnd) {
                startToEndOf(splitGuideline)
                endToStartOf(rightPaddingSpace)
                marginStart = gap
            } else {
                startToEndOf(leftPaddingSpace)
                endToStartOf(splitGuideline)
                marginEnd = gap
            }
        }
    }

    private fun updateBarPaneConstraints(onEnd: Boolean) {
        val gap = dp(LANDSCAPE_SPLIT_GAP_DP) / 2
        kawaiiBar.view.updateLayoutParams<LayoutParams> {
            clearHorizontalConstraints()
            if (onEnd) {
                startToEndOf(splitGuideline)
                endToStartOf(rightPaddingSpace)
                marginStart = gap
            } else {
                startToEndOf(leftPaddingSpace)
                endToStartOf(splitGuideline)
                marginEnd = gap
            }
        }
    }

    private fun LayoutParams.clearHorizontalConstraints() {
        startToStart = unset
        startToEnd = unset
        endToStart = unset
        endToEnd = unset
        marginStart = 0
        marginEnd = 0
    }

    private fun updateBottomBarPadding(sidePadding: Int) {
        val fallbackInset = dp(12)
        val extraInset = dp(4)
        val leftInset = max(fallbackInset, bottomLeftCornerRadius + extraInset)
        val rightInset = max(fallbackInset, bottomRightCornerRadius + extraInset)
        val landscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val (leftColumnWidth, rightColumnWidth) = sideColumnWidths(sidePadding)
        globalBottomBar.setPadding(
            if (landscape) 0 else max(sidePadding, leftInset),
            0,
            if (landscape) 0 else max(sidePadding, rightInset),
            0
        )
        languageButton.updateLayoutParams<ConstraintLayout.LayoutParams> {
            leftMargin = if (landscape) (leftColumnWidth - dp(48)) / 2 else 0
        }
        clipboardButton.updateLayoutParams<ConstraintLayout.LayoutParams> {
            rightMargin = if (landscape) (rightColumnWidth - dp(48)) / 2 else 0
        }
    }

    override fun onApplyWindowInsets(insets: WindowInsets): WindowInsets {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            bottomLeftCornerRadius =
                insets.getRoundedCorner(RoundedCorner.POSITION_BOTTOM_LEFT)?.radius ?: 0
            bottomRightCornerRadius =
                insets.getRoundedCorner(RoundedCorner.POSITION_BOTTOM_RIGHT)?.radius ?: 0
        }
        updateSidePaddingSpaces(keyboardSidePaddingPx)
        updateBottomBarPadding(keyboardSidePaddingPx)
        updateLandscapePanelLayout()
        bottomPaddingSpace.updateLayoutParams<LayoutParams> {
            bottomMargin = getNavBarBottomInset(insets)
        }
        return insets
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        updateKeyboardSize()
    }

    /**
     * called when [InputView] is about to show, or restart
     */
    fun startInput(info: EditorInfo, capFlags: CapabilityFlags, restarting: Boolean = false) {
        broadcaster.onStartInput(info, capFlags)
        returnKeyDrawable.updateDrawableOnEditorInfo(info)
        if (focusChangeResetKeyboard || !restarting) {
            windowManager.attachWindow(KeyboardWindow)
        }
    }

    /** called when [InputView] is hidden, or its field left */
    fun finishInput() {
        broadcaster.onFinishInput()
    }

    override fun onStartHandleFcitxEvent() {
        val inputPanelData = fcitx.runImmediately { inputPanelCached }
        val inputMethodEntry = fcitx.runImmediately { inputMethodEntryCached }
        val statusAreaActions = fcitx.runImmediately { statusAreaActionsCached }
        arrayOf(
            FcitxEvent.InputPanelEvent(inputPanelData),
            FcitxEvent.IMChangeEvent(inputMethodEntry),
            FcitxEvent.StatusAreaEvent(
                FcitxEvent.StatusAreaEvent.Data(statusAreaActions, inputMethodEntry)
            )
        ).forEach { handleFcitxEvent(it) }
    }

    override fun handleFcitxEvent(it: FcitxEvent<*>) {
        when (it) {
            is FcitxEvent.CandidateListEvent -> {
                broadcaster.onCandidateUpdate(it.data)
            }
            is FcitxEvent.ClientPreeditEvent -> {
                preeditEmptyState.updatePreeditEmptyState(clientPreedit = it.data)
                broadcaster.onClientPreeditUpdate(it.data)
            }
            is FcitxEvent.InputPanelEvent -> {
                preeditEmptyState.updatePreeditEmptyState(preedit = it.data.preedit)
                broadcaster.onInputPanelUpdate(it.data)
            }
            is FcitxEvent.IMChangeEvent -> {
                broadcaster.onImeUpdate(it.data)
            }
            is FcitxEvent.StatusAreaEvent -> {
                punctuation.updatePunctuationMapping(it.data.actions)
                broadcaster.onStatusAreaUpdate(it.data.actions)
            }
            else -> {}
        }
    }

    fun updateSelection(start: Int, end: Int) {
        broadcaster.onSelectionUpdate(start, end)
    }

    @RequiresApi(Build.VERSION_CODES.R)
    fun handleInlineSuggestions(response: InlineSuggestionsResponse): Boolean {
        return kawaiiBar.handleInlineSuggestions(response)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        // the scopes are torn down on detach; a re-attached view would silently do nothing
        if (!viewScope.isActive) Timber.e(IllegalStateException("InputView re-attached after detach"))
    }

    override fun onDetachedFromWindow() {
        windowManager.onActiveWindowChanged = null
        advancedPrefs.unregisterOnChangeListener(onKeyboardSizeChangeListener)
        keyboardPrefs.unregisterOnChangeListener(onKeyboardSizeChangeListener)
        // replaced (a rotation, a theme) its windows are never detached: what they had going,
        // the microphone above all, stops here
        broadcaster.onFinishInput()
        // clear DynamicScope, implies that InputView should not be attached again after detached.
        scope.clear()
        viewScope.cancel()
        super.onDetachedFromWindow()
    }

}
