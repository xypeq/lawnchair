package app.lawnchair

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.input.InputManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.InputDevice

/**
 * Holding a volume button changes the volume through key repeat, which Android can only turn off
 * for every button at once. This keeps it off, except while a physical keyboard is connected.
 *
 * Does nothing unless WRITE_SECURE_SETTINGS was granted through adb.
 */
class VolumeHoldGuard(private val context: Context) : InputManager.InputDeviceListener {

    private val inputManager = context.getSystemService(InputManager::class.java)

    fun start() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        val permission = context.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS)
        if (permission != PackageManager.PERMISSION_GRANTED) return
        inputManager.registerInputDeviceListener(this, Handler(Looper.getMainLooper()))
        update()
    }

    override fun onInputDeviceAdded(deviceId: Int) = update()

    override fun onInputDeviceRemoved(deviceId: Int) = update()

    override fun onInputDeviceChanged(deviceId: Int) = update()

    private fun update() {
        val repeat = inputManager.inputDeviceIds.any { id ->
            val device = inputManager.getInputDevice(id)
            device != null && !device.isVirtual && device.isExternal &&
                device.keyboardType == InputDevice.KEYBOARD_TYPE_ALPHABETIC
        }
        try {
            val resolver = context.contentResolver
            Settings.Secure.putInt(resolver, "key_repeat_enabled", if (repeat) 1 else 0)
            Settings.Secure.putInt(resolver, "key_repeat_timeout", if (repeat) 400 else 600_000)
            Log.i("VolumeHoldGuard", "key repeat " + if (repeat) "on" else "off")
        } catch (e: RuntimeException) {
            Log.w("VolumeHoldGuard", "Couldn't change key repeat", e)
        }
    }
}
