> **Note:** This is a vibe coded project and was built by Claude Code, working iteratively with the project owner across design, implementation, review, testing, and fixes, feel free to add your own tests and verification, open issues or reuse.

# HeatBlend

An Android app for the **UNI-T UTi260M** USB thermal camera (256 x 192 pixels). It shows the live thermal picture, measures
temperatures, takes photos and videos, and blends the thermal picture with the phone's own camera.

**This is a beta.** It is an independent project, not made or supported by UNI-T.

<img src="docs/images/landscape.jpg" width="800" alt="Live view with the phone sideways: thermal picture, measuring tools and readings">

## Why this app

The camera's own app has few options, a poor blend with the phone camera, no calibration, and feels slow. HeatBlend was
started to get more out of the same camera.

## Features

**Live view**
- Hottest, coldest and centre temperature, in °C or °F
- Five palettes: Iron, Rainbow, White hot, Black hot, Arctic
- Colour range: automatic, or fixed by you
- Camera range: Normal, High, or switched automatically
- Freeze, zoom up to 8x, full screen, upright and sideways, rotate and flip
- Smoothing (2x or 4x), noise filter and detail boost. They change only the picture, never a reading

**Measuring**
- Up to 6 tools at once: spots, lines, boxes and circles, with highest, lowest and average
- The difference between two tools, and a graph of the temperature along a line
- High and low alarms: the phone vibrates and the areas past the limit are coloured

**Accuracy**
- Emissivity from a list of 28 materials, typed in, or saved as your own material
- Find emissivity: works it out with a contact thermometer or a piece of tape
- Your own calibration at one or two points, separate for each camera range, and easy to undo
- Flatten: removes the warm ring at the edge of the picture
- Shutter now, or hold the shutter off for 2 minutes

**Blend with the phone's camera**
- Thermal, Mix with a strength slider, Photo, or picture in picture
- Line the two pictures up by hand or with Auto-align, and match their timing

**Photos, videos and gallery**
- Photos keep the raw temperature of every pixel. Videos can too, and can record sound
- Open a capture later to add tools and change the palette, colour range, calibration or unit
- Export all temperatures of a picture as CSV
- Share or delete several captures at once

**Extras**
- Temperature log: a graph of the markers and tools for up to 24 hours, with CSV export
- Difference: shows what became warmer or cooler since a reference picture
- Focus aid: shows how close the camera's focus ring is to the sharpest point

**Private:** the app has no internet permission. Nothing leaves the phone unless you share it.

## Compared with UNI-T's app

UNI-T's side is what we found in its Android app, version 4.1.2, with this camera. Other versions may differ.

| | HeatBlend | UNI-T's app |
|---|---|---|
| Picture colours | made from the measured temperatures | made from the camera's ready-made picture |
| Spot readings | 0.1 degree | cut to whole degrees |
| Your own calibration | in the app, never written to the camera | none for normal use |
| Blend | position, size and timing can be adjusted | the two pictures did not line up and lagged each other |
| Measuring on a saved photo | up to 6 tools of any kind | up to 3 points, 3 lines and 3 boxes |
| Measuring on a saved video | yes, if raw data was on | no |
| Temperature log, difference picture, focus aid, CSV export | yes | not found |
| Internet permission | no | yes |
| PDF report | no | yes |
| "HD" picture (AI upscaling) | no, only smoothing | yes |
| Date and place on the picture | date only | both |
| Other UNI-T cameras | no | yes, several models |

Both apps have emissivity, distance, alarms, automatic range switching, and photos and videos with sound.

## Limits

**Of the camera**
- 256 x 192 pixels at 25 pictures a second.
- Small things read too cold. A target needs about 10 x 10 pixels, in focus. A soldering iron tip read 30 to 40 % too low.
- Normal range measures up to 185 °C. High goes to about 550 °C according to the manual, but we have checked it only to
  about 288 °C, and its steps are coarser.
- In the first 45 seconds or so readings can jump by up to 2 °C, and they can drift while the camera warms up.
- The picture stands still for half a second about once a minute, when the camera's shutter closes.

**Of the app**
- Accuracy has not been checked against a reference instrument over the whole range.
- Emissivity, distance and surrounding temperature can't be changed after a capture: the camera has already used them.
- Blend lines up only at the distance where you aligned it. Closer or farther things are shifted.
- Auto-align often finds no match. Line the pictures up by hand instead.
- Videos keep raw temperatures only in Thermal and picture in picture, not in Mix or Photo.
- A video stops by itself at 3.9 GB or when less than 300 MB is free on the phone.
- The temperature log has a gap while the app is in the background, unless a video is recording.
- English only, and only a few phone models have been tried.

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
3. The picture appears after about 10 seconds. Wait about 45 seconds before you trust a reading: the camera is still
   settling.

## Good to know

- **Focus matters.** The camera has a manual focus ring, and a blurred small object reads too cold.
- **Shiny metal** reads wrong with any thermal camera. Put a piece of tape on it and measure the tape.
- **">185 °C"** means the target is too hot for the Normal range. Switch the camera range to High or Auto.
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
