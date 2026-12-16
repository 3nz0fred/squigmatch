# Fit EQ for the connected device (design)

User request (2026-12-16): "can we add a usb/bluetooth device to the eq fit". The user chose "Connected device first".

## What changes

- **Connected device in the list.** The Fit EQ "Device" list on the IEMs and Headphones tabs gains the connected USB or Bluetooth EQ device. It sits at the top, labelled "<name> (connected)", and is selected automatically when it appears.
  - The device must be supported and writable, as detected by the Device EQ tab.
  - It uses that device's own `DeviceProfile` (`info.profile`, the same class as `squigmatch.devices.DeviceProfile`): band count, gain, Q, frequency range, step sizes and shelf limits.
  - Shelves are allowed only if the device has both LSC and HSC (`info.types`).
- **The four fixed entries stay.** Equalizer APO, the two generics and Qudelix-5K remain below it.
- **When the device disconnects:**
  - Its entry is removed.
  - If it was selected, the list falls back to the entry selected before it.
  - A fit already made stays visible.
- **Saved profiles and start-up defaults.** A saved profile or start-up default that names the connected device by name restores it while it is connected. Otherwise the existing fallback applies.
- **"Send to device" button.**
  - It sits beside Fit EQ and is shown only while a connected device is selected and a fit exists.
  - It runs the existing Device EQ write flow for this tab's fit (`DeviceTab.write_fit(kind)`). That flow does the fit preview, confirmation, write and read-back. Its re-fit is then "direct" (rounding only), because the fit already respects the device's limits.
- **Wiring.**
  - The Device EQ tab emits a signal with the currently selected supported device info (or None) whenever its device list or selection changes.
  - The main window passes it to both workspaces.
  - No new scanning: the existing Device EQ discovery is reused.

## Non-goals

- No new device drivers.
- No list of every catalogue device.
- No change to how the Device EQ tab writes.

## Tests

- **Connected entry.** A fake supported `DeviceInfo` appears at the top as "(connected)", gets selected, and sets the fit limits (bands, gain, Q, shelves).
- **Disconnect.** Removing it restores the previous selection.
- **Shelves.** These are disabled for a device without LSC/HSC.
- **Send to device.** It is visible only with a connected device and a fit, and calls `write_fit(kind)`.
- **Unsupported or read-only devices** never appear.
