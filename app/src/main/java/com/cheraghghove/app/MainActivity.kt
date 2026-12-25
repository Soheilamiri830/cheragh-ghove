package com.cheraghghove.app

import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.animation.ValueAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.CountDownTimer
import android.os.PowerManager
import android.view.View
import android.view.WindowManager
import android.view.animation.AccelerateDecelerateInterpolator
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import com.cheraghghove.app.databinding.ActivityMainBinding
import com.cheraghghove.app.databinding.DialogColorPickerBinding
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity() {

    enum class LightMode {
        STEADY, STROBE, SOS, SCREEN
    }

    private lateinit var binding: ActivityMainBinding
    private lateinit var torchController: TorchController
    private lateinit var soundEffects: SoundEffects
    private lateinit var hapticHelper: HapticHelper

    private val prefs by lazy { getSharedPreferences("cheragh_ghove_prefs", Context.MODE_PRIVATE) }

    private var currentMode: LightMode = LightMode.STEADY
    private var isActive: Boolean = false
    private var isScreenLightVisible: Boolean = false
    private var ignoreExternalCallbackUntil: Long = 0L

    private var torchStrength: Float = 1.0f
    private var strobeHz: Int = 6
    private var screenColor: Int = Color.WHITE
    private var screenBrightness: Float = 1.0f
    private var selectedTimerMinutes: Int = 0

    private var keepScreenOn: Boolean = true
    private var hapticEnabled: Boolean = true
    private var soundEnabled: Boolean = true

    private var patternJob: Job? = null
    private var countDownTimer: CountDownTimer? = null
    private var glowAnimator: ObjectAnimator? = null
    private var wakeLock: PowerManager.WakeLock? = null

    private val presetColors = listOf(
        Color.parseColor("#FFFFFF"), // Pure White
        Color.parseColor("#FFE0B2"), // Warm White
        Color.parseColor("#FF1744"), // Night Red
        Color.parseColor("#FFB300"), // Amber
        Color.parseColor("#80D8FF"), // Ice Blue
        Color.parseColor("#69F0AE")  // Soft Green
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        WindowCompat.setDecorFitsSystemWindows(window, true)

        soundEffects = SoundEffects()
        hapticHelper = HapticHelper(this)
        torchController = TorchController(this) { externalEnabled ->
            runOnUiThread {
                if (System.currentTimeMillis() < ignoreExternalCallbackUntil) return@runOnUiThread
                if (currentMode == LightMode.STEADY && isActive != externalEnabled) {
                    isActive = externalEnabled
                    updatePowerUi()
                    updateWakeLockState()
                }
            }
        }

        loadPreferences()
        setupUi()
        updateModeUi()
        updatePowerUi()
        applyKeepScreenOn()

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (isScreenLightVisible) {
                    playFeedback(false)
                    hideScreenLightOverlay()
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        })

        if (!torchController.hasFlash) {
            Toast.makeText(this, R.string.msg_no_flash, Toast.LENGTH_LONG).show()
            binding.chipScreen.isChecked = true
            currentMode = LightMode.SCREEN
            updateModeUi()
        }
    }

    override fun onStart() {
        super.onStart()
        torchController.registerCallback()
    }

    override fun onStop() {
        super.onStop()
        torchController.unregisterCallback()
    }

    override fun onDestroy() {
        stopPatternLoop()
        cancelTimer()
        releaseWakeLock()
        glowAnimator?.cancel()
        if (isFinishing && (currentMode == LightMode.STROBE || currentMode == LightMode.SOS)) {
            torchController.setTorch(false)
        }
        soundEffects.release()
        super.onDestroy()
    }

    private fun loadPreferences() {
        keepScreenOn = prefs.getBoolean(KEY_KEEP_SCREEN_ON, true)
        hapticEnabled = prefs.getBoolean(KEY_HAPTIC, true)
        soundEnabled = prefs.getBoolean(KEY_SOUND, true)
        strobeHz = prefs.getInt(KEY_STROBE_HZ, 6).coerceIn(1, 15)
        torchStrength = prefs.getFloat(KEY_TORCH_STRENGTH, 1.0f).coerceIn(0.1f, 1.0f)
        screenColor = prefs.getInt(KEY_SCREEN_COLOR, Color.WHITE)
        screenBrightness = prefs.getFloat(KEY_SCREEN_BRIGHTNESS, 1.0f).coerceIn(0.1f, 1.0f)
    }

    private fun setupUi() {
        // Power button
        binding.btnPower.setOnClickListener {
            togglePower()
        }

        // Mode chips
        binding.chipSteady.setOnClickListener { switchMode(LightMode.STEADY) }
        binding.chipStrobe.setOnClickListener { switchMode(LightMode.STROBE) }
        binding.chipSos.setOnClickListener { switchMode(LightMode.SOS) }
        binding.chipScreen.setOnClickListener { switchMode(LightMode.SCREEN) }

        // Torch strength slider (Android 13+ supported devices)
        binding.sliderStrength.value = (torchStrength * 100f).roundToInt().toFloat().coerceIn(10f, 100f)
        binding.tvStrengthValue.text = formatPercent((torchStrength * 100f).roundToInt())
        binding.sliderStrength.addOnChangeListener { _, value, fromUser ->
            if (fromUser) {
                torchStrength = (value / 100f).coerceIn(0.1f, 1.0f)
                prefs.edit().putFloat(KEY_TORCH_STRENGTH, torchStrength).apply()
                binding.tvStrengthValue.text = formatPercent(value.roundToInt())
                if (isActive && currentMode == LightMode.STEADY) {
                    ignoreExternalCallbackUntil = System.currentTimeMillis() + 300L
                    torchController.setTorch(true, torchStrength)
                }
            }
        }

        // Strobe frequency slider
        binding.sliderStrobe.value = strobeHz.toFloat()
        binding.tvStrobeValue.text = getString(R.string.label_hz_value, toPersianDigits(strobeHz.toString()))
        binding.sliderStrobe.addOnChangeListener { _, value, fromUser ->
            if (fromUser) {
                strobeHz = value.roundToInt().coerceIn(1, 15)
                prefs.edit().putInt(KEY_STROBE_HZ, strobeHz).apply()
                binding.tvStrobeValue.text = getString(R.string.label_hz_value, toPersianDigits(strobeHz.toString()))
            }
        }

        // Screen light presets & controls
        val swatchViews = listOf(
            binding.swatchWhite,
            binding.swatchWarm,
            binding.swatchRed,
            binding.swatchAmber,
            binding.swatchBlue,
            binding.swatchGreen
        )
        val overlaySwatchViews = listOf(
            binding.overlaySwatchWhite,
            binding.overlaySwatchWarm,
            binding.overlaySwatchRed,
            binding.overlaySwatchAmber,
            binding.overlaySwatchBlue,
            binding.overlaySwatchGreen
        )

        presetColors.forEachIndexed { index, color ->
            applySwatchStyle(swatchViews[index], color, color == screenColor)
            applySwatchStyle(overlaySwatchViews[index], color, color == screenColor)

            val clickListener = View.OnClickListener {
                playFeedback(true)
                setScreenColor(color)
            }
            swatchViews[index].setOnClickListener(clickListener)
            overlaySwatchViews[index].setOnClickListener(clickListener)
        }

        binding.btnCustomColor.setOnClickListener {
            playFeedback(true)
            showCustomColorDialog()
        }
        binding.btnOverlayCustomColor.setOnClickListener {
            playFeedback(true)
            showCustomColorDialog()
        }

        binding.sliderScreenBrightness.value = (screenBrightness * 100f).roundToInt().toFloat().coerceIn(10f, 100f)
        binding.sliderOverlayBrightness.value = (screenBrightness * 100f).roundToInt().toFloat().coerceIn(10f, 100f)
        binding.tvScreenBrightnessValue.text = formatPercent((screenBrightness * 100f).roundToInt())

        val brightnessListener: (Float, Boolean) -> Unit = { value, fromUser ->
            if (fromUser) {
                screenBrightness = (value / 100f).coerceIn(0.1f, 1.0f)
                prefs.edit().putFloat(KEY_SCREEN_BRIGHTNESS, screenBrightness).apply()
                binding.tvScreenBrightnessValue.text = formatPercent(value.roundToInt())
                binding.sliderScreenBrightness.value = value
                binding.sliderOverlayBrightness.value = value
                if (isScreenLightVisible) {
                    applyWindowBrightness(screenBrightness)
                }
            }
        }
        binding.sliderScreenBrightness.addOnChangeListener { _, value, fromUser -> brightnessListener(value, fromUser) }
        binding.sliderOverlayBrightness.addOnChangeListener { _, value, fromUser -> brightnessListener(value, fromUser) }

        binding.btnOpenScreenLight.setOnClickListener {
            playFeedback(true)
            showScreenLightOverlay()
        }

        binding.screenLightOverlay.setOnClickListener {
            val isVisible = binding.screenLightControls.visibility == View.VISIBLE
            binding.screenLightControls.visibility = if (isVisible) View.GONE else View.VISIBLE
            binding.tvScreenOverlayHint.visibility = if (isVisible) View.GONE else View.VISIBLE
        }
        binding.btnOverlayClose.setOnClickListener {
            playFeedback(false)
            hideScreenLightOverlay()
        }

        // Timer chips
        binding.chipTimerOff.setOnClickListener { selectTimer(0) }
        binding.chipTimer1.setOnClickListener { selectTimer(1) }
        binding.chipTimer5.setOnClickListener { selectTimer(5) }
        binding.chipTimer10.setOnClickListener { selectTimer(10) }
        binding.chipTimer30.setOnClickListener { selectTimer(30) }

        // Switches
        binding.switchWakeLock.isChecked = keepScreenOn
        binding.switchWakeLock.setOnCheckedChangeListener { _, checked ->
            keepScreenOn = checked
            prefs.edit().putBoolean(KEY_KEEP_SCREEN_ON, checked).apply()
            applyKeepScreenOn()
            playFeedback(checked)
        }

        binding.switchHaptic.isChecked = hapticEnabled
        binding.switchHaptic.setOnCheckedChangeListener { _, checked ->
            hapticEnabled = checked
            prefs.edit().putBoolean(KEY_HAPTIC, checked).apply()
            if (checked) hapticHelper.tick()
        }

        binding.switchSound.isChecked = soundEnabled
        binding.switchSound.setOnCheckedChangeListener { _, checked ->
            soundEnabled = checked
            prefs.edit().putBoolean(KEY_SOUND, checked).apply()
            if (checked) soundEffects.playSwitchClick(true)
        }
    }

    private fun switchMode(newMode: LightMode) {
        if (currentMode == newMode) return
        if (newMode != LightMode.SCREEN && !torchController.hasFlash) {
            Toast.makeText(this, R.string.msg_no_flash, Toast.LENGTH_SHORT).show()
            binding.chipScreen.isChecked = true
            return
        }

        playFeedback(true)
        val wasActive = isActive
        currentMode = newMode
        updateModeUi()

        if (wasActive) {
            stopPatternLoop()
            if (newMode == LightMode.SCREEN) {
                ignoreExternalCallbackUntil = System.currentTimeMillis() + 300L
                torchController.setTorch(false)
                showScreenLightOverlay()
            } else {
                hideScreenLightOverlay(turnOffState = false)
                startActiveMode()
            }
        }
        updatePowerUi()
    }

    private fun togglePower() {
        if (currentMode == LightMode.SCREEN) {
            if (isScreenLightVisible) {
                playFeedback(false)
                hideScreenLightOverlay()
            } else {
                playFeedback(true)
                showScreenLightOverlay()
            }
            return
        }

        if (!torchController.hasFlash) {
            Toast.makeText(this, R.string.msg_no_flash, Toast.LENGTH_SHORT).show()
            return
        }

        if (isActive) {
            playFeedback(false)
            turnEverythingOff()
        } else {
            playFeedback(true)
            startActiveMode()
        }
    }

    private fun startActiveMode() {
        isActive = true
        stopPatternLoop()

        when (currentMode) {
            LightMode.STEADY -> {
                ignoreExternalCallbackUntil = System.currentTimeMillis() + 350L
                val ok = torchController.setTorch(true, torchStrength)
                if (!ok) {
                    isActive = false
                    Toast.makeText(this, R.string.msg_torch_error, Toast.LENGTH_SHORT).show()
                }
            }

            LightMode.STROBE -> {
                patternJob = lifecycleScope.launch {
                    var on = true
                    while (isActive && currentMode == LightMode.STROBE) {
                        ignoreExternalCallbackUntil = System.currentTimeMillis() + 250L
                        torchController.setTorch(on, torchStrength)
                        on = !on
                        val halfPeriodMs = (500L / strobeHz.coerceIn(1, 15)).coerceAtLeast(30L)
                        delay(halfPeriodMs)
                    }
                }
            }

            LightMode.SOS -> {
                // International Morse code: ... --- ...
                val dot = 200L
                val dash = 600L
                val symGap = 200L
                val letterGap = 600L
                val wordGap = 1400L
                val steps = listOf(
                    true to dot, false to symGap, true to dot, false to symGap, true to dot,
                    false to letterGap,
                    true to dash, false to symGap, true to dash, false to symGap, true to dash,
                    false to letterGap,
                    true to dot, false to symGap, true to dot, false to symGap, true to dot,
                    false to wordGap
                )
                patternJob = lifecycleScope.launch {
                    var idx = 0
                    while (isActive && currentMode == LightMode.SOS) {
                        val (lit, duration) = steps[idx]
                        ignoreExternalCallbackUntil = System.currentTimeMillis() + 350L
                        torchController.setTorch(lit, torchStrength)
                        delay(duration)
                        idx = (idx + 1) % steps.size
                    }
                }
            }

            LightMode.SCREEN -> showScreenLightOverlay()
        }

        if (isActive && selectedTimerMinutes > 0 && countDownTimer == null) {
            startTimer(selectedTimerMinutes)
        }
        updatePowerUi()
        updateWakeLockState()
    }

    private fun turnEverythingOff() {
        isActive = false
        stopPatternLoop()
        ignoreExternalCallbackUntil = System.currentTimeMillis() + 350L
        if (torchController.hasFlash) {
            torchController.setTorch(false)
        }
        if (isScreenLightVisible) {
            hideScreenLightOverlay(turnOffState = false)
        }
        cancelTimer()
        updatePowerUi()
        updateWakeLockState()
    }

    private fun stopPatternLoop() {
        patternJob?.cancel()
        patternJob = null
    }

    private fun showScreenLightOverlay() {
        isScreenLightVisible = true
        isActive = true
        binding.screenLightOverlay.setBackgroundColor(screenColor)
        binding.screenLightOverlay.visibility = View.VISIBLE
        binding.screenLightControls.visibility = View.VISIBLE
        binding.tvScreenOverlayHint.visibility = View.VISIBLE

        val useDarkUi = isColorBright(screenColor)
        val hintColor = if (useDarkUi) Color.parseColor("#CC1A1D24") else Color.parseColor("#EEFFFFFF")
        binding.tvScreenOverlayHint.setTextColor(hintColor)

        applyWindowBrightness(screenBrightness)
        hideSystemBars()

        if (selectedTimerMinutes > 0 && countDownTimer == null) {
            startTimer(selectedTimerMinutes)
        }
        updatePowerUi()
        updateWakeLockState()
    }

    private fun hideScreenLightOverlay(turnOffState: Boolean = true) {
        isScreenLightVisible = false
        binding.screenLightOverlay.visibility = View.GONE
        applyWindowBrightness(WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE)
        showSystemBars()
        if (turnOffState) {
            isActive = false
            cancelTimer()
            updatePowerUi()
            updateWakeLockState()
        }
    }

    private fun setScreenColor(color: Int) {
        screenColor = color
        prefs.edit().putInt(KEY_SCREEN_COLOR, color).apply()
        if (isScreenLightVisible) {
            binding.screenLightOverlay.setBackgroundColor(color)
            val useDarkUi = isColorBright(color)
            binding.tvScreenOverlayHint.setTextColor(
                if (useDarkUi) Color.parseColor("#CC1A1D24") else Color.parseColor("#EEFFFFFF")
            )
        }
        updateSwatchSelection()
    }

    private fun updateSwatchSelection() {
        val mainSwatches = listOf(
            binding.swatchWhite,
            binding.swatchWarm,
            binding.swatchRed,
            binding.swatchAmber,
            binding.swatchBlue,
            binding.swatchGreen
        )
        val overlaySwatches = listOf(
            binding.overlaySwatchWhite,
            binding.overlaySwatchWarm,
            binding.overlaySwatchRed,
            binding.overlaySwatchAmber,
            binding.overlaySwatchBlue,
            binding.overlaySwatchGreen
        )
        presetColors.forEachIndexed { index, color ->
            applySwatchStyle(mainSwatches[index], color, color == screenColor)
            applySwatchStyle(overlaySwatches[index], color, color == screenColor)
        }
    }

    private fun applySwatchStyle(view: View, color: Int, selected: Boolean) {
        val density = resources.displayMetrics.density
        val strokeWidth = if (selected) (3f * density).roundToInt() else (1f * density).roundToInt()
        val strokeColor = if (selected) {
            ContextCompat.getColor(this, R.color.accent_amber)
        } else {
            Color.parseColor("#44FFFFFF")
        }
        view.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(color)
            setStroke(strokeWidth, strokeColor)
        }
    }

    private fun showCustomColorDialog() {
        val dialogBinding = DialogColorPickerBinding.inflate(layoutInflater)
        val hsv = FloatArray(3)
        Color.colorToHSV(screenColor, hsv)

        dialogBinding.sliderHue.value = hsv[0]
        dialogBinding.sliderSaturation.value = hsv[1] * 100f
        dialogBinding.sliderValue.value = (hsv[2] * 100f).coerceAtLeast(15f)

        fun refreshPreview() {
            val h = dialogBinding.sliderHue.value
            val s = dialogBinding.sliderSaturation.value / 100f
            val v = dialogBinding.sliderValue.value / 100f
            val previewColor = Color.HSVToColor(floatArrayOf(h, s, v))
            dialogBinding.viewColorPreview.background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 16f * resources.displayMetrics.density
                setColor(previewColor)
                setStroke(2, Color.parseColor("#44FFFFFF"))
            }
            dialogBinding.tvHexCode.text = String.format(Locale.US, "#%06X", 0xFFFFFF and previewColor)
        }

        refreshPreview()
        dialogBinding.sliderHue.addOnChangeListener { _, _, _ -> refreshPreview() }
        dialogBinding.sliderSaturation.addOnChangeListener { _, _, _ -> refreshPreview() }
        dialogBinding.sliderValue.addOnChangeListener { _, _, _ -> refreshPreview() }

        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.title_custom_color)
            .setView(dialogBinding.root)
            .setPositiveButton(R.string.action_select) { _, _ ->
                val chosen = Color.HSVToColor(
                    floatArrayOf(
                        dialogBinding.sliderHue.value,
                        dialogBinding.sliderSaturation.value / 100f,
                        dialogBinding.sliderValue.value / 100f
                    )
                )
                setScreenColor(chosen)
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    private fun selectTimer(minutes: Int) {
        playFeedback(true)
        selectedTimerMinutes = minutes
        if (minutes == 0) {
            cancelTimer()
        } else if (isActive) {
            startTimer(minutes)
        } else {
            binding.tvTimerBadge.visibility = View.VISIBLE
            binding.tvTimerBadge.text = getString(
                R.string.label_timer_ready,
                toPersianDigits(minutes.toString())
            )
        }
    }

    private fun startTimer(minutes: Int) {
        cancelTimer()
        val totalMs = minutes * 60_000L
        binding.tvTimerBadge.visibility = View.VISIBLE
        countDownTimer = object : CountDownTimer(totalMs, 1000L) {
            override fun onTick(millisUntilFinished: Long) {
                val totalSec = (millisUntilFinished / 1000L).toInt()
                val m = totalSec / 60
                val s = totalSec % 60
                val formatted = String.format(Locale.US, "%02d:%02d", m, s)
                binding.tvTimerBadge.text = getString(
                    R.string.label_timer_countdown,
                    toPersianDigits(formatted)
                )
            }

            override fun onFinish() {
                binding.tvTimerBadge.visibility = View.GONE
                if (hapticEnabled) hapticHelper.tick(durationMs = 80L, amplitude = 220)
                if (soundEnabled) soundEffects.playSwitchClick(false)
                turnEverythingOff()
                Toast.makeText(this@MainActivity, R.string.msg_timer_finished, Toast.LENGTH_SHORT).show()
            }
        }.start()
    }

    private fun cancelTimer() {
        countDownTimer?.cancel()
        countDownTimer = null
        if (selectedTimerMinutes == 0) {
            binding.tvTimerBadge.visibility = View.GONE
        } else if (!isActive) {
            binding.tvTimerBadge.visibility = View.VISIBLE
            binding.tvTimerBadge.text = getString(
                R.string.label_timer_ready,
                toPersianDigits(selectedTimerMinutes.toString())
            )
        }
    }

    private fun updateModeUi() {
        binding.layoutTorchStrength.visibility =
            if (currentMode != LightMode.SCREEN && torchController.supportsStrengthControl) View.VISIBLE else View.GONE
        binding.layoutStrobe.visibility = if (currentMode == LightMode.STROBE) View.VISIBLE else View.GONE
        binding.layoutSosInfo.visibility = if (currentMode == LightMode.SOS) View.VISIBLE else View.GONE
        binding.layoutScreenPreview.visibility = if (currentMode == LightMode.SCREEN) View.VISIBLE else View.GONE

        binding.tvModeBadge.text = when (currentMode) {
            LightMode.STEADY -> getString(R.string.mode_steady)
            LightMode.STROBE -> getString(R.string.mode_strobe)
            LightMode.SOS -> getString(R.string.mode_sos)
            LightMode.SCREEN -> getString(R.string.mode_screen)
        }
    }

    private fun updatePowerUi() {
        val accentAmber = ContextCompat.getColor(this, R.color.accent_amber)
        val accentRed = ContextCompat.getColor(this, R.color.accent_red)
        val inactiveBg = ContextCompat.getColor(this, R.color.surface_button_off)
        val darkIcon = ContextCompat.getColor(this, R.color.bg_obsidian)
        val lightIcon = ContextCompat.getColor(this, R.color.text_primary)

        glowAnimator?.cancel()

        if (isActive) {
            val activeColor = if (currentMode == LightMode.SOS) accentRed else accentAmber
            binding.btnPower.backgroundTintList = ColorStateList.valueOf(activeColor)
            binding.ivPowerIcon.imageTintList = ColorStateList.valueOf(darkIcon)
            binding.tvPowerStatus.text = when (currentMode) {
                LightMode.STEADY -> getString(R.string.status_on)
                LightMode.STROBE -> getString(R.string.status_strobe_on)
                LightMode.SOS -> getString(R.string.status_sos_on)
                LightMode.SCREEN -> getString(R.string.status_screen_on)
            }
            binding.tvPowerStatus.setTextColor(activeColor)

            binding.powerGlowOuter.visibility = View.VISIBLE
            binding.powerGlowInner.visibility = View.VISIBLE
            val glowColor = if (currentMode == LightMode.SOS) {
                Color.parseColor("#66FF1744")
            } else {
                Color.parseColor("#66FFB300")
            }
            binding.powerGlowInner.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(glowColor)
            }
            val outerGlowColor = if (currentMode == LightMode.SOS) {
                Color.parseColor("#28FF1744")
            } else {
                Color.parseColor("#28FFB300")
            }
            binding.powerGlowOuter.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(outerGlowColor)
            }

            val scaleX = PropertyValuesHolder.ofFloat(View.SCALE_X, 1.0f, 1.12f)
            val scaleY = PropertyValuesHolder.ofFloat(View.SCALE_Y, 1.0f, 1.12f)
            val alpha = PropertyValuesHolder.ofFloat(View.ALPHA, 0.55f, 1.0f)
            glowAnimator = ObjectAnimator.ofPropertyValuesHolder(
                binding.powerGlowOuter, scaleX, scaleY, alpha
            ).apply {
                duration = if (currentMode == LightMode.SOS) 550L else 1200L
                repeatCount = ValueAnimator.INFINITE
                repeatMode = ValueAnimator.REVERSE
                interpolator = AccelerateDecelerateInterpolator()
                start()
            }
        } else {
            binding.btnPower.backgroundTintList = ColorStateList.valueOf(inactiveBg)
            binding.ivPowerIcon.imageTintList = ColorStateList.valueOf(lightIcon)
            binding.tvPowerStatus.text = getString(R.string.status_off)
            binding.tvPowerStatus.setTextColor(ContextCompat.getColor(this, R.color.text_secondary))
            binding.powerGlowOuter.visibility = View.INVISIBLE
            binding.powerGlowInner.visibility = View.INVISIBLE
        }
    }

    private fun applyKeepScreenOn() {
        if (keepScreenOn) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    private fun updateWakeLockState() {
        if (isActive && (currentMode == LightMode.STROBE || currentMode == LightMode.SOS || selectedTimerMinutes > 0)) {
            if (wakeLock == null) {
                val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "CheraghGhove::TorchWakeLock")
                wakeLock?.setReferenceCounted(false)
            }
            if (wakeLock?.isHeld == false) {
                // Safe max timeout of 60 minutes
                wakeLock?.acquire(60 * 60 * 1000L)
            }
        } else {
            releaseWakeLock()
        }
    }

    private fun releaseWakeLock() {
        try {
            if (wakeLock?.isHeld == true) {
                wakeLock?.release()
            }
        } catch (_: Exception) {
            // Ignore
        }
    }

    private fun applyWindowBrightness(value: Float) {
        val params = window.attributes
        params.screenBrightness = value
        window.attributes = params
    }

    private fun hideSystemBars() {
        val controller = WindowInsetsControllerCompat(window, binding.root)
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
    }

    private fun showSystemBars() {
        val controller = WindowInsetsControllerCompat(window, binding.root)
        controller.show(WindowInsetsCompat.Type.systemBars())
    }

    private fun playFeedback(turningOn: Boolean) {
        if (hapticEnabled) hapticHelper.tick()
        if (soundEnabled) soundEffects.playSwitchClick(turningOn)
    }

    private fun isColorBright(color: Int): Boolean {
        val r = Color.red(color) * 0.299
        val g = Color.green(color) * 0.587
        val b = Color.blue(color) * 0.114
        return (r + g + b) > 160
    }

    private fun formatPercent(value: Int): String = "${toPersianDigits(value.toString())}٪"

    private fun toPersianDigits(input: String): String {
        val map = charArrayOf('۰', '۱', '۲', '۳', '۴', '۵', '۶', '۷', '۸', '۹')
        return buildString(input.length) {
            for (ch in input) {
                if (ch in '0'..'9') append(map[ch - '0']) else append(ch)
            }
        }
    }

    companion object {
        private const val KEY_KEEP_SCREEN_ON = "keep_screen_on"
        private const val KEY_HAPTIC = "haptic"
        private const val KEY_SOUND = "sound"
        private const val KEY_STROBE_HZ = "strobe_hz"
        private const val KEY_TORCH_STRENGTH = "torch_strength"
        private const val KEY_SCREEN_COLOR = "screen_color"
        private const val KEY_SCREEN_BRIGHTNESS = "screen_brightness"
    }
}
