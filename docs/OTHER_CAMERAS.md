# Using HeatBlend with another camera

HeatBlend is built for the UNI-T UTi260M and has only been tested with it. There is no camera plug-in system: supporting
another model means changing the code. This page says where.

## First, learn how your camera works

1. **USB ids and descriptors.** `lsusb -v` on Linux or USBView on Windows. Note the vendor and product id, the formats
   and frame sizes, the endpoint type and the payload size.
2. **Where the temperatures are.** Many of these cameras send a double-height frame: a picture half and a raw 16-bit half.
   Save one frame and look at both halves.
3. **From raw value to degrees.** Try `raw / 64 - 273.15` on something you can measure. Compare at least two
   temperatures, for example ice water and hot water. Some cameras need a table or per-unit calibration instead.
4. **Limits.** What the camera sends before it is ready, where the raw value stops when it is too hot, and what a shutter
   event looks like.

**Don't send your camera the commands from [CAMERA_PROTOCOL.md](CAMERA_PROTOCOL.md) to see what happens.** The same bytes
can mean something else there. Start with the picture alone, without any command.

## What to change

Paths are under `app/src/main/java/io/github/mazengomaa/heatblend/` unless they start with `app/` or `cpp/`
(`app/src/main/cpp/`).

| What | Where |
|---|---|
| USB ids that open the app | `app/src/main/res/xml/device_filter.xml` (decimal numbers) |
| USB ids the app looks for | `usb/AndroidUsbHost.kt` |
| Stream format, frame index, alternate setting | `cpp/uvc/uvc_probe.cpp`, `cpp/usb/usb_session.cpp` |
| Bytes per frame | `cpp/uvc/frame_assembler.h`, `core/Frame.kt` |
| Picture size (`W`, `H`), where the raw half starts | `core/Frame.kt` |
| Raw value to temperature | `rawToCelsius` in `core/Frame.kt`; search for `/ 64` and `273.15` as well |
| Blank start and over-range values | `core/Frame.kt` |
| Shutter detection | `core/FfcDetector.kt` |
| Commands and the allow-list | `core/VendorCommand.kt` |
| What is sent after connecting | `usb/CameraConnection.kt` |
| When the range switches | `core/GainPolicy.kt` |
| Default Blend alignment (field of view, lens distance) | `blend/BlendGeometry.kt` |
| Simulated camera for the tests | `app/src/sharedTest/` (`SimCamera.kt`) |

If your camera needs no commands, make `CameraConnection` skip the init commands and the range switch. The picture, the
measuring tools, photos, videos and Blend work without them.

Raw captures (`.tir`, `.trv`) hold the picture size in their header, but the reader accepts only 256 x 192.

## Then test

1. Put a few raw frames of your camera in `app/src/test/resources/frames/` and update `frames.json`.
2. Run the tests ([DEVELOPMENT.md](DEVELOPMENT.md)).
3. Plug the camera in with all commands off. Add them one at a time.
4. Compare the readings with a thermometer before you trust them.
