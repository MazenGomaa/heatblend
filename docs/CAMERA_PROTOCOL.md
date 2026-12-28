# Camera protocol

How the UNI-T UTi260M USB thermal camera talks to a phone, as HeatBlend uses it. Everything here was measured on
**one** camera. Another unit or firmware may differ, so check before you rely on a number.

Read [Never send these](#never-send-these) before you send the camera anything.

## USB

| Item | Value |
|---|---|
| Vendor / product id | `0x0BDA` / `0x5830` |
| Speed | USB 2.0 high speed |
| Interface 0 | UVC VideoControl; vendor commands also go to it |
| Interface 1 | UVC VideoStreaming, isochronous IN endpoint `0x81` |
| Format | 1: uncompressed YUY2, 25 fps only |
| Frame 1 | 256 x 192: picture only, no temperatures |
| Frame 2 | 256 x 384: picture plus raw temperatures (the one to use) |

Alternate settings of interface 1, in bytes per microframe: 1 = 128, 2 = 512, 3 = 1024, **4 = 1536**, 5 = 2048,
6 = 2688, 7 = 3072. The camera asks for 1536, so use alternate setting 4.

Android's Java USB API has no isochronous transfers. The app opens the device in Java, passes the file descriptor to
native code and streams with libusb (`libusb_wrap_sys_device`).

## Starting the stream

No vendor command is needed to get the picture and the temperatures.

1. Claim interfaces 0 and 1, set interface 1 to alternate setting 0.
2. `SET_CUR VS_PROBE` (`0x21, 0x01, wValue 0x0100, wIndex 1`), 26 bytes: `bmHint` 1, format 1, frame 2, interval 400000.
3. `GET_CUR VS_PROBE` (`0xA1, 0x81`): expect a frame size of 196,608 and a payload size of 1536.
4. `SET_CUR VS_COMMIT` (`wValue 0x0200`) with the bytes from step 3.
5. Set interface 1 to alternate setting 4 and queue isochronous transfers on `0x81`.
6. Build frames from the packets.

**Queue size.** The app queues 12 transfers of 16 packets. One phone tore every frame with 256 or more packets in
flight, and another refused transfers of 32 packets with `ENOMEM`.

**Building frames.** Each packet starts with a 12-byte UVC header (length, flags, PTS, SCR). A frame ends at the EOF bit
or when the FID bit flips. Keep only frames of exactly 196,608 bytes. The camera sets the error bit on normal packets,
so ignore it.

## Frame layout

| Bytes | Content |
|---|---|
| 0 to 98,303 | 256 x 192 YUYV picture, already contrast-adjusted by the camera. All chroma bytes are 128 |
| 98,304 to 196,607 | 256 x 192 raw temperatures, unsigned 16 bit, little-endian |

There is no frame counter or other extra data in the frame.

## Temperature

```
T (deg C) = raw / 64 - 273.15
```

- The formula is the same in both gains. It already includes the emissivity set in the camera.
- **Blank start:** for about 4 s every raw value is `0x8000`. That is "not ready", not a temperature.
- **Settling:** the first shutter events shift the whole picture by up to about 2 degrees. Trust absolute readings
  after about 45 s.
- **Over range:** in HIGH gain the raw value stops at exactly **29,328** (185.1 deg C). Show that and above as "over
  range", never as a temperature.
- **Edge ring:** an even surface reads warmer towards the corners, about 1 degree with the lens cap on. It follows
  `b * r^2` (r = 0 in the centre, 1 in the corners). `b` changes with the temperatures of camera and scene, so it has
  to be fitted each time. This is what Flatten does.
- **Small targets read low.** A target needs about 10 x 10 pixels, in focus. A soldering iron tip 2 to 3 pixels wide
  read 35 to 40 % low.

## Gain

| Gain | Id | Range | Steps near room temperature |
|---|---|---|---|
| HIGH (at power-on) | 1 | to 185 deg C | fine |
| LOW | 0 | 288 deg C seen, the top is unknown | about 0.5 deg C |

The camera never switches gain by itself. The app shows HIGH gain as "Normal" and LOW gain as "High" range.

**Switch only while streaming.** The command keeps the camera busy for about 2.6 s and the picture stands still for
about 4 s. Without a stream the same command hung the camera until it was unplugged.

## Shutter

The camera closes a shutter now and then to correct its sensor. Meanwhile it keeps sending frames on time, but each one
is **byte for byte the same** as the one before, for about 0.5 s. Live frames always differ through noise, so two equal
raw halves in a row mean "calibrating".

At power-on the automatic shutter is on. It runs often in the first 90 s, then about once a minute.

## Vendor commands

Control requests with a vendor type and an **interface** recipient, `wValue` always `0x0078`:

| Direction | bmRequestType | bRequest |
|---|---|---|
| Out | `0x41` | `0x45` |
| In | `0xC1` | `0x44` |

`wIndex` picks a window:

| wIndex | Use |
|---|---|
| `0x1D00` | 8-byte header of a command without data |
| `0x9D00` | 8-byte header of a command with data |
| `0x1D08` | the data, or a short result |
| `0x1D10` | the result of a property read |
| `0x0200` | status, 1 byte |

After sending, read the status until the camera is done: `0x00` done, `0x01` busy, `0x0A` unknown id, `0x0E` not now.
An error stays until the next command.

**Check the host first.** Some USB drivers change the low byte of `wIndex` (WinUSB on Windows does; Android and libusbK
do not). Data would then be written as a header. Read device info 0 first: if the answer is the header you just sent,
send nothing else.

### Commands the app sends

| Command | Header (hex) | Then |
|---|---|---|
| Device info `t` (0 to 7) | `05 84 t 00 00 00 00 n` to `0x1D00` | read `n` bytes from `0x1D08`; n = 8, 8, 8, 26, 4, 50, 48, 16 |
| Read property | `14 GG 00 id 00 00 00 00` to `0x9D00` | write `00 00 00 00 00 00 00 02` to `0x1D08`, read 2 bytes (big-endian) from `0x1D10` |
| Write property | `14 SS 00 id 00 00 vH vL` to `0x9D00` | write 8 zero bytes to `0x1D08` |
| Sensor temperature | `0D 8B 00 00 00 00 00 02` to `0x1D00` | read 2 bytes (big-endian) from `0x1D08`; a raw count, scale unknown |
| Shutter now | `0D C1 00 00 00 00 00 00` to `0x1D00` | refused with `0x0E` during the start-up shutter events |

Property groups:

| Group | Read `GG` | Write `SS` |
|---|---|---|
| Temperature | `85` | `C5` |
| Shutter | `82` | `C2` |
| Image | `83` | `C3` |

Properties the app may write, with the values it allows (`APP_WRITES` in `core/VendorCommand.kt`):

| Group | Id | Meaning | Values | At power-on |
|---|---|---|---|---|
| Temperature | 0 | distance, 1/128 m | 0 to 25600 | 32 |
| Temperature | 1 | ambient (reflected) temperature, K | 230 to 500 | 300 |
| Temperature | 3 | emissivity, 128 = 1.00 | 1 to 128 | 128 |
| Temperature | 5 | gain | 0 LOW, 1 HIGH | 1 |
| Shutter | 0 | automatic shutter | 0, 1 | 1 |
| Shutter | 1, 2 | shortest and longest time between shutters, s | 0 to 655 | 5, 90 |
| Shutter | 6 | any-interval setting | 0 to 655 | 4 |
| Image | 2 | sharpening, picture half only | 0 to 4 | 2 |
| Image | 9 | mirror: 1 left-right, 2 up-down, 3 both; raw half too | 0 to 3 | 0 |

- The camera applies emissivity itself, with the ambient temperature as the reflected one.
- Changing the distance from 0.25 m to 5 m made no difference that could be measured.
- **None of these survive unplugging.** Send them again after every connect.

### Order at connect

1. Start the stream and wait for the first picture that is not blank.
2. Read device info 0 (the `wIndex` check above).
3. Automatic shutter on, then mirror.
4. Emissivity, distance and ambient temperature.
5. Read the gain. Switch it only if the user chose another range.

## Never send these

These command words can overwrite the camera's factory calibration, its flash or its firmware, or read parts of the
flash you have no use for. The damage may be permanent. They are listed only so that you can block them:

`0x0801` `0x0805` `0x0B01` `0x0E01` `0x0E0D` `0x0114` `0x8201` `0xC108` `0xC109` `0xC201` `0xC203`

- On the wire a command word is little-endian: `0x8201` would start with `01 82`.
- `ForbiddenWordsTest` fails if any of them appears under `app/src/main`.
- Don't scan for unknown commands on a camera you want to keep.

**Also never read (`GET_CUR`) selector 11 of UVC extension unit 4.** One read hung the camera until it was unplugged.
