# Rokid Hermes

[![Buy Me a Coffee](https://cdn.buymeacoffee.com/buttons/v2/default-yellow.png)](https://buymeacoffee.com/goofoo)

An Android voice client for [Nous Research Hermes Agent](https://github.com/NousResearch/hermes-agent) on **Rokid Style** glasses — speak to the glasses mic, get Hermes responses spoken back through the glasses speakers via ElevenLabs TTS.

---

## How it works

```
Glasses mic
    ↓  Bluetooth
Android SpeechManager
    ↓  transcript
HermesClient  ──── ACP JSON-RPC 2.0 over WebSocket ────▶  Hermes Agent (server)
    ↑  streaming chunks                                        ↓
ElevenLabsClient  ◀──────────────────────────────────  full response
    ↓  mp3
AudioQueuePlayer
    ↓  Bluetooth
Glasses speakers
```

1. App connects to your Hermes server over WebSocket using the **ACP protocol**
2. Sends `initialize` → `resume_session` (or `new_session`) handshake
3. Glasses mic captures speech → transcript sent as `prompt`
4. Server streams `agent_message_chunk` events back
5. When stream ends, full response is synthesized via ElevenLabs and played through the glasses
6. Listening resumes automatically

---

## Requirements

- Android 8+ (API 26)
- Rokid Style glasses paired via Bluetooth (or any BT audio device)
- A running **Hermes Agent** instance accessible on your local network
- An **ElevenLabs API key** + voice ID for TTS

---

## Server setup

Hermes uses the **ACP (Agent Client Protocol)** — JSON-RPC 2.0 over stdio by default.
To expose it over WebSocket (required for this Android app), run a simple bridge:

```bash
pip install hermes-agent websockets

# Start Hermes ACP in WebSocket bridge mode (port 7778)
python -m acp_adapter.entry --transport websocket --port 7778
```

Or use any stdio↔WebSocket bridge. The app connects to `ws://<host>:7778` by default.

---

## Setup

1. Open in Android Studio and build the `app` module
2. Install on your phone and launch **Rokid Hermes**
3. Tap **Settings** and configure:
   - **Hermes host** — IP address of your server (e.g. `192.168.1.100`)
   - **Hermes ACP port** — default `7778`
   - **ElevenLabs API key**
   - **ElevenLabs voice ID** — default `21m00Tcm4TlvDq8ikWAM` (Rachel)
4. Tap **Save**, then **Start listening**
5. Put on your glasses and start talking

---

## Project structure

```
app/src/main/java/com/rokid/hermes/
├── HermesProtocol.kt     ACP JSON-RPC message builders + inbound message parser
├── HermesClient.kt       WebSocket client — initialize → session → prompt → stream
├── HermesService.kt      Foreground service — owns the full pipeline
├── SpeechManager.kt      Android SpeechRecognizer with continuous listening
├── ElevenLabsClient.kt   ElevenLabs TTS → raw mp3 bytes
├── AudioQueuePlayer.kt   Sequential mp3 playback via MediaPlayer
├── Prefs.kt              SharedPreferences wrapper (host, port, keys, session ID)
├── MainActivity.kt       Status display + start/stop controls
└── SettingsActivity.kt   Host, port, ElevenLabs key + voice configuration
```

---

## ACP Protocol

The app implements a subset of the Hermes Agent Client Protocol (ACP):

| Direction | Method | Purpose |
|-----------|--------|---------|
| → Server | `initialize` | Announce client, negotiate protocol version |
| → Server | `new_session` | Start a fresh conversation |
| → Server | `resume_session` | Restore a previous session by ID |
| → Server | `prompt` | Send a user voice transcript |
| → Server | `cancel` | Cancel an in-flight prompt |
| ← Server | `notifications/message` | Streaming `agent_message_chunk` events |
| ← Server | result (to `prompt`) | `stop_reason` when stream ends |
| ← Server | result (to session) | `session_id` confirmed |

Session IDs are persisted in `SharedPreferences` and automatically resumed on reconnect. If the server rejects the saved session, a new one is created transparently.

---

## License

MIT
