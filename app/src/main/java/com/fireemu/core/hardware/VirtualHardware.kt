package com.fireemu.core.hardware

/**
 * How a piece of "virtual hardware" is provided to the guest.
 *
 *  - [EMULATED]: modelled by the emulation backend itself (display, input
 *    injection, sensors forwarded from the Android sensor manager).
 *  - [HOST_PASSTHROUGH]: backed by a real Android device capability
 *    (camera, microphone, location) with the matching runtime permission.
 *  - [SIMULATED]: a software stand-in with no real counterpart (virtual SIM,
 *    telephony/SMS). Simulated services never place real calls or messages.
 *  - [UNSUPPORTED]: not available in FireEmu; shown so users are not misled.
 */
enum class HardwareSupport { EMULATED, HOST_PASSTHROUGH, SIMULATED, UNSUPPORTED }

data class VirtualHardwareItem(
    val id: String,
    val name: String,
    val description: String,
    val support: HardwareSupport,
    /** Android runtime permission needed for host passthrough, if any. */
    val androidPermission: String? = null,
    val enabledByDefault: Boolean = true
)

/**
 * The virtual-hardware catalogue, honestly labelled.
 *
 * Items only become functional for a guest once a native backend is linked;
 * the toggles in FireEmu record user intent and are passed to the backend
 * at start time. Nothing here is faked before then.
 */
object VirtualHardwareCatalog {

    val items: List<VirtualHardwareItem> = listOf(
        VirtualHardwareItem(
            id = "touchscreen",
            name = "Touchscreen",
            description = "Host touches are injected into the guest display; multi-touch is forwarded when the backend supports it.",
            support = HardwareSupport.EMULATED
        ),
        VirtualHardwareItem(
            id = "keyboard",
            name = "Keyboard",
            description = "Hardware and on-screen Android keyboard input is forwarded to the guest.",
            support = HardwareSupport.EMULATED
        ),
        VirtualHardwareItem(
            id = "audio_out",
            name = "Audio output",
            description = "Guest audio is played through the Android audio output device.",
            support = HardwareSupport.EMULATED
        ),
        VirtualHardwareItem(
            id = "microphone",
            name = "Microphone",
            description = "Guest microphone input is captured from the host microphone. Requires the microphone permission.",
            support = HardwareSupport.HOST_PASSTHROUGH,
            androidPermission = "android.permission.RECORD_AUDIO",
            enabledByDefault = false
        ),
        VirtualHardwareItem(
            id = "camera",
            name = "Camera",
            description = "Guest camera requests use the host camera (rear/front). Requires the camera permission.",
            support = HardwareSupport.HOST_PASSTHROUGH,
            androidPermission = "android.permission.CAMERA",
            enabledByDefault = false
        ),
        VirtualHardwareItem(
            id = "wifi",
            name = "Wi-Fi networking",
            description = "Guest network traffic uses the host connection (NAT). Wi-Fi scan results and toggling are simulated by the backend.",
            support = HardwareSupport.SIMULATED,
            enabledByDefault = true
        ),
        VirtualHardwareItem(
            id = "bluetooth",
            name = "Bluetooth",
            description = "Bluetooth radio state is simulated for the guest; no host Bluetooth devices are paired or exposed.",
            support = HardwareSupport.SIMULATED,
            enabledByDefault = false
        ),
        VirtualHardwareItem(
            id = "gps",
            name = "GPS / location",
            description = "Guest location comes from the host location provider when permitted, otherwise from a simulated route. Requires the location permission for host data.",
            support = HardwareSupport.HOST_PASSTHROUGH,
            androidPermission = "android.permission.ACCESS_FINE_LOCATION",
            enabledByDefault = false
        ),
        VirtualHardwareItem(
            id = "accelerometer",
            name = "Accelerometer & orientation",
            description = "Host accelerometer/orientation sensors are forwarded to the guest so rotation and shake work.",
            support = HardwareSupport.EMULATED
        ),
        VirtualHardwareItem(
            id = "gyroscope",
            name = "Gyroscope",
            description = "Host gyroscope is forwarded when present; the guest falls back to accelerometer-only if the host has none.",
            support = HardwareSupport.EMULATED,
            enabledByDefault = false
        ),
        VirtualHardwareItem(
            id = "sim",
            name = "Virtual SIM",
            description = "A simulated SIM card (IMSI/ICCID generated per device profile) so Firefox OS telephony UI works offline. It has no carrier and cannot register on a real network.",
            support = HardwareSupport.SIMULATED
        ),
        VirtualHardwareItem(
            id = "telephony",
            name = "Phone calls (simulated)",
            description = "The guest dialer and in-call UI are simulated inside the guest. Calls never leave the emulator and no real phone network is used.",
            support = HardwareSupport.SIMULATED
        ),
        VirtualHardwareItem(
            id = "sms",
            name = "SMS (simulated)",
            description = "Messages exchanged with the guest stay inside FireEmu. No real SMS are sent or received.",
            support = HardwareSupport.SIMULATED
        ),
        VirtualHardwareItem(
            id = "sdcard",
            name = "Virtual SD card",
            description = "A per-device storage directory/image is mounted as the guest SD card and managed from FireEmu's File Manager.",
            support = HardwareSupport.EMULATED
        ),
        VirtualHardwareItem(
            id = "battery",
            name = "Battery",
            description = "Guest battery level follows the host battery, with an override in emulator settings.",
            support = HardwareSupport.SIMULATED
        ),
        VirtualHardwareItem(
            id = "nfc",
            name = "NFC",
            description = "NFC is not provided by current FireEmu backends and is reported as unsupported to the guest.",
            support = HardwareSupport.UNSUPPORTED,
            enabledByDefault = false
        ),
        VirtualHardwareItem(
            id = "fm_radio",
            name = "FM radio",
            description = "FM radio hardware is not emulated; the guest app will report that no radio is available.",
            support = HardwareSupport.UNSUPPORTED,
            enabledByDefault = false
        )
    )

    fun byId(id: String): VirtualHardwareItem? = items.firstOrNull { it.id == id }

    fun defaultEnabledIds(): Set<String> = items.filter { it.enabledByDefault }.map { it.id }.toSet()
}
