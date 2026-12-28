> **Note:** This is a vibe coded project and was built by Claude Code, working iteratively with the project owner across design, implementation, review, testing, and fixes, feel free to add your own tests and verification, open issues or reuse.

# HeatBlend

An Android app for the **UNI-T UTi260M** USB thermal camera (256 x 192 pixels). It shows the live thermal picture, measures
temperatures, takes photos and videos, and blends the thermal picture with the phone's own camera.

**This is a beta.** It is an independent project, not made or supported by UNI-T.

<img src="docs/images/landscape.jpg" width="800" alt="Live view with the phone sideways: thermal picture, measuring tools and readings">

## Why this app

The camera's own app has few options, a poor blend with the phone camera, no calibration, and feels slow. HeatBlend was
started to get more out of the same camera.

## What it does

- **Live view:** hottest, coldest and centre temperature, several colour palettes, automatic or fixed colour range, freeze,
  zoom and full screen.
- **Measuring:** spots, lines and boxes, the difference between two of them, and high and low alarms.
- **Accuracy:** emissivity with a list of materials, your own calibration at one or two points, and Flatten, which removes
  the warm ring at the edge of the picture.
- **Blend:** the thermal picture mixed with the phone's camera, or one inside the other. You can line the two up and match
  their timing.
- **Photos and videos:** photos keep the raw temperatures and videos can too, so you can measure
  again later in the gallery.
- **Extras:** a temperature log with a graph and CSV export, the difference from a reference picture, and a focus aid for
  the camera's focus ring.
- **Private:** the app has no internet permission. Nothing leaves the phone unless you share it.

## Pictures

| Measuring | Blend with the phone's camera | Temperature log | A saved photo |
|---|---|---|---|
| <img src="docs/images/measure.jpg" width="200" alt="Spots, a line, a box and a circle with their readings"> | <img src="docs/images/blend_mix.jpg" width="200" alt="Thermal picture mixed with the phone's camera"> | <img src="docs/images/log.jpg" width="200" alt="Temperature log with its graph"> | <img src="docs/images/viewer.jpg" width="200" alt="A saved photo opened in the gallery"> |

All pictures show the same plain wall with small pieces of foil on it. The colours look strong because the whole wall is
within about 2 °C. The curve in the log is example data.

## What you need

- A UNI-T UTi260M (USB id `0BDA:5830`).
- A 64-bit (arm64) phone with Android 10 or newer and USB OTG.

## Install

1. Download the APK from [Releases](../../releases) and open it on the phone. Android asks you to allow installing from
   this source.
2. Plug in the camera and allow the app to use it.
3. The picture appears after about 4 seconds. Wait about 45 seconds before you trust a reading: the camera is still
   settling.

## Good to know

- **Focus matters.** The camera has a manual focus ring, and a blurred small object reads too cold.
- **Shiny metal** reads wrong with any thermal camera. Put a piece of tape on it and measure the tape.
- **Two ranges.** Normal measures up to 185 °C. High goes further but in coarser steps. Above the limit the app shows
  ">185 °C" instead of a wrong number.
- **The picture stands still for half a second** about once a minute. That is the camera's shutter, not a fault.
- **Auto-align** in Blend often finds no match. Line the pictures up by hand instead.
- **Not a certified instrument.** Don't use it for medical decisions or anything where a wrong reading is dangerous.

## Your files

| Folder | Content |
|---|---|
| `Pictures/HeatBlend` | photos |
| `Movies/HeatBlend` | videos |
| `Documents/HeatBlend` | raw temperatures, settings of each capture, CSV files |
| `Download/HeatBlend` | the app's log, when you save it |

The log names your phone model and may hold the camera's serial number. Look through it before you post it.

## Is it safe for the camera?

The app sends only commands from a short fixed list, for settings such as emissivity and range. They are gone when you
unplug the camera. It never writes the camera's calibration, flash or firmware, and a test checks that those command codes
are not in the app.

## Other cameras

Only the UTi260M is supported and tested. To make the app work with another camera you have to change the code:
[docs/OTHER_CAMERAS.md](docs/OTHER_CAMERAS.md) shows where.

## For developers

- [docs/DEVELOPMENT.md](docs/DEVELOPMENT.md): building, tests, code layout, log and file formats
- [docs/CAMERA_PROTOCOL.md](docs/CAMERA_PROTOCOL.md): how the camera talks over USB, including the commands you must never
  send
- [docs/OTHER_CAMERAS.md](docs/OTHER_CAMERAS.md): using another camera

## Licence

MIT, see [LICENSE](LICENSE). The app uses [libusb](https://libusb.info) 1.0.27, unmodified, as its own shared library under
the LGPL-2.1 ([licence text](app/src/main/cpp/third_party/libusb/COPYING)).
