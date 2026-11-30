# Audio to PC

Streams SolanoMusic's post-DSP playback PCM to a PC on the same local network. The Android player remains the audio source: the PCM tap copies the active player's processed audio without using the microphone, `MediaProjection`, or `AudioRecord`.

## Use
1. Add the **Audio to PC** tile: swipe down twice, pencil/edit icon, drag the tile in.
2. Tap it. SolanoMusic starts its local stream server; Android does not show a screen-capture or microphone prompt.
3. Open the link shown on the PC browser (same Wi-Fi) and press **Listen**. The link is stable, so you can bookmark it.

Other players: `vlc "http://IP:8765/stream.wav?k=CODE"` or
`ffplay -fflags nobuffer -flags low_delay "http://IP:8765/stream.wav?k=CODE"`.

Over USB, no Wi-Fi: `adb forward tcp:8765 tcp:8765` and open `http://localhost:8765/?k=CODE`.

## Notes
- The stream is normalized to 48 kHz, stereo, signed 16-bit PCM. Source rates are resampled by the PCM tap.
- Bit-perfect USB output is temporarily bypassed while PC audio is active because it skips the normal DSP sink. It can be selected again after PC audio stops and the next audio format is configured.
- The `k=` code keeps other devices on the network from listening. The service stops itself after 15 min with no listener.
- Typical delay depends on the PC receiver's buffer; fine for music, not for lip-sync with video. Raise the buffer on the page if audio stutters.

## Play on a PC (picker)
With SolanoMusic PC open on the same Wi-Fi, tap the **Connect to a PC** button in the player (the
"devices" icon, next to the computer icon, which keeps its own behaviour: share the link): the phone lists the PCs it
finds (mDNS `_solanomusic._tcp`). The first time with each PC, type the 6-digit code the PC shows; after
that it is remembered. Picking a PC makes the phone call the PC's control API (`/connect`), and the PC
starts pulling `/stream.wav` on its own. Stopping the service sends `/disconnect`.
**Share link** in the picker (and the tile's link dialog, and the computer button) still works, for networks where discovery fails.
The control client is a plain socket (`PcHttp`) because the app forbids cleartext HTTP.

## Audio path

`PrecisionAudioSink` copies the active player's Float32 block immediately after `DspChain.process`. `PcAudioPcmTap` converts mono/stereo input to 48 kHz stereo PCM16 and enqueues the resulting chunks in a bounded queue. A dedicated worker forwards them to the existing server; slow network clients can cause old queued chunks to be dropped, but cannot block the audio-renderer thread. The existing `/stream.wav`, WebSocket, pairing, discovery, control API, and Windows receiver protocol remain unchanged.
