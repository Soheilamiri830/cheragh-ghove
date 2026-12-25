package com.cheraghghove.app

import android.content.Context
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import kotlin.math.roundToInt

class TorchController(
    context: Context,
    private val onExternalStateChanged: (Boolean) -> Unit
) {
    private val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    private val mainHandler = Handler(Looper.getMainLooper())

    var cameraId: String? = null
        private set

    var hasFlash: Boolean = false
        private set

    var maxStrengthLevel: Int = 1
        private set

    val supportsStrengthControl: Boolean
        get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && maxStrengthLevel > 1

    @Volatile
    var isTorchCurrentlyOn: Boolean = false
        private set

    private var callbackRegistered = false

    private val torchCallback = object : CameraManager.TorchCallback() {
        override fun onTorchModeChanged(id: String, enabled: Boolean) {
            if (id == cameraId) {
                isTorchCurrentlyOn = enabled
                onExternalStateChanged(enabled)
            }
        }

        override fun onTorchModeUnavailable(id: String) {
            if (id == cameraId) {
                isTorchCurrentlyOn = false
                onExternalStateChanged(false)
            }
        }
    }

    init {
        findFlashCamera()
    }

    private fun findFlashCamera() {
        try {
            var fallbackId: String? = null
            for (id in cameraManager.cameraIdList) {
                val chars = cameraManager.getCameraCharacteristics(id)
                val flashAvailable = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                if (!flashAvailable) continue

                val facing = chars.get(CameraCharacteristics.LENS_FACING)
                if (facing == CameraCharacteristics.LENS_FACING_BACK) {
                    cameraId = id
                    readStrengthCapability(chars)
                    break
                } else if (fallbackId == null) {
                    fallbackId = id
                }
            }
            if (cameraId == null && fallbackId != null) {
                cameraId = fallbackId
                val chars = cameraManager.getCameraCharacteristics(fallbackId)
                readStrengthCapability(chars)
            }
            hasFlash = cameraId != null
        } catch (_: Exception) {
            hasFlash = false
            cameraId = null
        }
    }

    private fun readStrengthCapability(chars: CameraCharacteristics) {
        maxStrengthLevel = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            chars.get(CameraCharacteristics.FLASH_INFO_STRENGTH_MAXIMUM_LEVEL) ?: 1
        } else {
            1
        }
    }

    fun registerCallback() {
        if (!callbackRegistered && hasFlash) {
            try {
                cameraManager.registerTorchCallback(torchCallback, mainHandler)
                callbackRegistered = true
            } catch (_: Exception) {
                // Ignore callback registration failure on restricted devices
            }
        }
    }

    fun unregisterCallback() {
        if (callbackRegistered) {
            try {
                cameraManager.unregisterTorchCallback(torchCallback)
            } catch (_: Exception) {
                // Ignore
            }
            callbackRegistered = false
        }
    }

    fun setTorch(enabled: Boolean, strengthRatio: Float = 1.0f): Boolean {
        val id = cameraId ?: return false
        return try {
            if (enabled) {
                if (supportsStrengthControl && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    val level = (strengthRatio.coerceIn(0.1f, 1.0f) * maxStrengthLevel)
                        .roundToInt()
                        .coerceIn(1, maxStrengthLevel)
                    cameraManager.turnOnTorchWithStrengthLevel(id, level)
                } else {
                    cameraManager.setTorchMode(id, true)
                }
            } else {
                cameraManager.setTorchMode(id, false)
            }
            isTorchCurrentlyOn = enabled
            true
        } catch (_: CameraAccessException) {
            false
        } catch (_: IllegalArgumentException) {
            false
        } catch (_: SecurityException) {
            false
        }
    }
}
