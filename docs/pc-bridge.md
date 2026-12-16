# PC bridge: driving the device from an agent on your computer

JetStream normally brings its own agent: you give it an API key and it calls the model itself.
The PC bridge is the other way round. An agent you already run on your computer, such as Claude
Code or Claude Desktop, signed in however you signed it in, uses the device through JetStream.
JetStream is then only the hands and eyes: it holds no model and no model credentials for this.

```
Claude Code / Claude Desktop  --MCP (stdio)-->  tools/jetstream-mcp/server.py
        --HTTP over `adb forward`, USB-->  JetStream on the device  -->  the screen
```

## What you need

- The device connected to the computer by USB, with USB debugging on.
- JetStream open, its accessibility service on, and **Settings > PC bridge** switched on.
- Python 3 and `adb` on the computer. Nothing else is installed.

## Claude Code

The repository has a `.mcp.json`, so Claude Code started in this folder offers the `jetstream`
server and asks once whether to trust it. Then ask for what you want, for example "turn on dark
theme on the tablet".

With a debug build the token is read over adb. With a release build, copy the token shown under
Settings > PC bridge into the environment before starting Claude Code:

```powershell
$env:JETSTREAM_BRIDGE_TOKEN = "<token from the app>"
```

With more than one device or emulator attached, also set `JETSTREAM_SERIAL` to the adb serial.

## Claude Desktop

Add this to Claude Desktop's own `claude_desktop_config.json` (Settings > Developer > Edit
Config), with the path to your copy of the repository, and restart it:

```json
{
  "mcpServers": {
    "jetstream": {
      "command": "python",
      "args": ["C:\\path\\to\\jetstream\\tools\\jetstream-mcp\\server.py"],
      "env": { "JETSTREAM_BRIDGE_TOKEN": "<token from the app>" }
    }
  }
}
```

## What it can and cannot do

- The tools are the same ones JetStream's own agent has (tap, scroll, type, open an app, the direct
  commands and so on), plus `look`, which returns the element list and, when asked, the screenshot.
- The same gate applies: blocked apps are neither shown nor touched, password fields are never
  typed into, and risky steps ask for Allow on the device's own screen.
- STOP on the pill, or volume-down twice, ends the action in hand and turns the computer away for
  15 seconds with a message telling its agent to ask you. The pill says "PC in control" while an
  action runs.
- Voice on the device does not go through this route. You type, or dictate, to the agent on the
  computer.
- It is slower than the built-in agent. On the emulator, through Claude Code: dark theme on in
  9.3 s against about 5.7 s through the API, and a three-step Settings search in 20.9 s against
  about 13 s.

## How it is kept local

- The app listens on the loopback address only, so nothing on Wi-Fi or the mobile network can
  reach it. A computer gets there through `adb forward`, which needs the USB debugging trust you
  gave that computer.
- Every request needs the token, which is random, made on the device when the bridge is first
  switched on, and never leaves it except by you copying it or, on a debug build, over adb.
- The bridge is off by default and stops listening the moment it is switched off.

## What this must not turn into

Anthropic's terms allow you to sign in to Claude Code and Anthropic's own apps with your plan,
and require products to use API keys. So this bridge never touches the sign-in of Claude Code or
Claude Desktop: it does not read their tokens or credential files, it is not a proxy that
forwards JetStream's own model requests on someone's plan, and JetStream has no "sign in with
Claude". If you are tempted to make the app's requests go out through a plan sign-in to save on
API cost, that is exactly the thing not to build. The agent runs in the unmodified client; the
bridge only carries tool calls.
