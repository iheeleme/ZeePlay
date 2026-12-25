# Buffered music (CarPlay main buffered audio)

Apple calls it "Enhanced buffering" ([WWDC23, Optimize CarPlay for vehicle systems](https://developer.apple.com/videos/play/wwdc2023/10150/)): for apps that support it, the iPhone sends music ahead of time and the car keeps the timing, so short wireless gaps are not heard. DiPlay implements the receiving side. It is off by default: **Settings → Advanced → Video and audio → Buffered music (experimental)**. The change applies at the next connection. Select **Reconnect now** to apply it during a session.

## What changes

- **Which apps:** Apple Music uses it; the SETUP names the client (`clientID=com.apple.Music`). Spotify kept the normal stream in my tests. Apps that do not use it are unaffected.
- **How much ahead:** the iPhone sent about 1 minute 43 seconds of music within 8 seconds, then topped it up as playback went on. During a Wi-Fi Direct reconnection the queue fell from 25 to 14 seconds and nothing was heard.
- **Playback:** the frames go to DiPlay's normal media renderer about one second ahead of playback, so audio focus, ducking under navigation and Siri, and the audio channel settings apply as for any music. Frames in that preload are retained until the estimated audible position passes them, so pausing and destroying the renderer does not discard the next second of music.
- **Limits and cancellation:** the advertised 8 MiB limit is enforced locally, including the outstanding renderer preload, with an additional two-minute frame-count limit. A full buffer applies TCP backpressure. Only the control session's peer address can claim the TCP stream. Pause, flush and close serialize with sink delivery, including a reentrant pause during renderer start; closing also cancels an accepted or waiting TCP sender. Invalid short framing closes this stream. A malformed control body, unsupported rate or unsupported packetization cannot start playback.

## How it works

Names come from the strings of Xcode's CarPlay Simulator and its CarPlaySDK; the behaviour was observed between DiPlay and an iPhone.

- **Offer:** `/info` carries `mainBufferedInfo` (an empty dictionary is accepted) and an `audioFormats` entry `{type 103, audioType media, audioOutputFormats AAC-LC}`. The iPhone proposes the session feature `mainBuffered` in its SETUP, and DiPlay enables it. Enabling the feature without `mainBufferedInfo`, or the reverse, makes the iPhone drop the session.
- **Ownership:** only one control session can own the shared buffered music renderer. A valid replacement cancels the previous TCP preload and completes its output cleanup before the new stream starts. Retired sessions cannot reclaim it with late SETUP/control/teardown requests; a fresh control session is required. Concurrent SETUP during retirement is declined. Session identities are weakly retained, and closed sessions cannot negotiate a new buffered stream.
- **Stream SETUP (type 103):** `ct 4` (AAC), `audioFormat`, `spf 1024`, `isMedia`, `clientID`, `streamConnectionID` and `shk` (the stream key). DiPlay answers `{type 103, dataPort, audioBufferSize}` and listens on TCP.
- **Data:** each frame is a 2-byte length (including itself), a 12-byte RTP header (sequence +1, timestamp +1024) and the payload sealed with ChaCha20-Poly1305 under `shk` (the header's timestamp and SSRC as associated data), followed by an 8-byte nonce. The payload is a raw AAC-LC access unit.
- **Control:**

  | Request | Body | Meaning |
  |---|---|---|
  | `SETRATE` | `{rtpTime, rate 1}` | start at that sample; the car answers with the anchor |
  | `GETANCHOR` | `{rate}` | the iPhone polls the anchor until it gets one |
  | `SETRATEANCHORTIME` | `{rate 0}` | pause |
  | `FLUSHBUFFERED` | `{flushUntilSeq, flushUntilTS}` | drop what was sent before (track change, seek) |

- **Anchor:** `{rtpTime, networkTimeSecs, networkTimeFrac, rate}`: sample `rtpTime` plays at that time on the session's timing clock. `networkTimeSecs` counts from the 1970 epoch (NTP seconds minus 2208988800) and `networkTimeFrac` is a 64-bit fraction. With NTP's 1900 seconds the iPhone sent only about 0.6 s and waited.
  The iPhone's clock counts its own uptime, so an anchor on the car's wall clock is some 57 years ahead: the iPhone sends well under a second of music and nothing plays, while its progress bar can still move. When the timing port has not answered, `NtpClock` therefore estimates the iPhone's clock from the previous session with the same phone (up to 10 minutes old) or from the screen stream's frame times. The log lines start with "Timing:".
- **/feedback** reports the buffered stream's position like the other audio streams.

## Lossless

Apple Music's lossless setting does not reach the car this way. With only PCM 48 kHz 16-bit, PCM 48 kHz 24-bit or ALAC 48 kHz 24-bit offered for type 103, the iPhone opened no music stream at all and played on its own speaker; offered together with AAC, it chose AAC. So over CarPlay the music arrives as AAC-LC (about 260 kbit/s measured). Whether another iOS version, or an offer we did not find, would allow a lossless buffered stream is not known.

## Tested

2024 BYD Tang (DiLink 5.0), iPhone on iOS 27, wireless CarPlay (Wi-Fi Direct and the car's hotspot), Apple Music:

- music played from the car, with pause, resume and track changes;
- navigation prompts ducked the music, a call paused it and it resumed afterwards, Siri worked over it (tested together with #295, which Siri needs on main); Spotify used the normal stream;
- unit tests cover the offer and disabled-output SETUP gate, authenticated frame opening and malformed headers, split/coalesced TCP framing, byte/frame limits, anchor format, wrap-safe timestamps, pause/resume preload retention, in-flight pause/flush/close ordering, accepted/waiting socket cancellation, and rejected SETUP replacements.

The hardware results above were supplied by the original author before the review corrections. The corrected bounded-buffer and pause/resume paths have source-level regression coverage; they have not been rerun on physical hardware by the reviewer. Recheck Apple Music pause/resume, seek/track change, navigation ducking and call/Siri interruption on the corrected build before treating this experimental option as generally supported.

## Limits

- Experimental and off by default; only AAC-LC is accepted, and APAC in the Zeekr edition (below).
- It cannot help when the link is slower than the music itself. With Wi-Fi Direct on 5 GHz (5745 MHz) while the car was also joined to a home network on 5 GHz (5200 MHz), the buffered stream arrived at 49–281 kbit/s, the queue never filled and the music stuttered; the normal stream (Spotify) stuttered as well, losing packets. A 2.4 GHz Wi-Fi Direct channel fixed both. The log line "Buffered audio: queued N s, received … kbit/s" shows which case applies.
- The anchor latency is a fixed estimate (about 400 ms), which only shifts the iPhone's progress bar slightly.
- Spatial audio is offered only by the Zeekr edition, with its setting on.

## Spatial audio (APAC, Zeekr edition, experimental)

Dolby Atmos tracks reach the car as APAC (Apple Positional Audio Codec) over the same buffered stream. It needs three things:

1. a build with the decoder: `-Papac=true`, see [ZEEKR-BUILD.md](ZEEKR-BUILD.md#spatial-audio-decoder-optional);
2. **Buffered music (experimental)** on;
3. **Spatial audio offer to the iPhone (experimental)** set to **Formats 68 (7.1.4), 67 as an index list**.

Without the decoder library the offer must stay off: the iPhone still opens the stream, and neither Atmos nor ordinary tracks play. The report then says `decoder library absent (build with -Papac=true)`.

What was observed between ZeePlay and an iPhone (iOS 27, Apple Music):

- **Offer:** the format indices go as a list in `audioOutputFormatsExtended`. The iPhone answers in the stream SETUP with `audioFormatIndex` 66 (5.1.2), 67 (7.1) or 68 (7.1.4), or 0x17 for AAC, and with `packetFormatAPAP=true`. Once this stream is agreed, ordinary AAC tracks use it too.
- **Framing (APAP):** a 4-byte big-endian length that counts itself; a 15-byte header with the media time (8 bytes), its timescale (4) and a sequence number (3); then a ChaCha20-Poly1305 payload. The payload is a list of tagged fields followed by the access unit. Field 18 is the decoder configuration: a `dapa` box for APAC, an MPEG-4 ES descriptor for AAC.
- **Control:** `SETRATE` starts at `mediaTimeValue / mediaTimeScale` instead of `rtpTime`; the scale varies (48000, 6000000, 1000000000). `FLUSHBUFFERED` carries `flushUntilMediaTimeValue`.
- **Playback:** APAC goes through `apac-core` to float PCM in 6 to 12 channels, reordered for Android; AAC goes to the platform decoder. The Zeekr 001's media bus has 12 channels (7.1.4), and the speaker order was confirmed by ear with the channel test in the Zeekr settings.
