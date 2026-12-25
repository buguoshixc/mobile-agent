# Real-Device Screenshots & Demo Media

This directory holds sanitized real-device screenshots and short demo GIFs / WebP recordings showcased in the root [README.md](../../../README.md) and [README_zh.md](../../../README_zh.md).

## Recommended Assets

| Filename | What to Capture | Recommended Aspect / Width |
| :--- | :--- | :--- |
| `01-chat-overlay.png` | Main Chat screen + floating edge ball / quick voice overlay | Portrait (~420–600px wide) |
| `02-model-presets.png` | Models tab showing 1-tap Provider & GUI-Specialist presets | Portrait (~420–600px wide) |
| `03-som-hitl.png` | Running status pill + Set-of-Mark (SoM) overlay or HITL approval card | Portrait (~420–600px wide) |
| `04-trace-inspector.png` | Trace Inspector showing MCP payloads, UI tree, SoM preview & sanitized export | Portrait (~420–600px wide) |
| `demo-hybrid-flow.gif` | 10–15s loop: voice/text command -> MCP or cross-app GUI execution -> completion | <= 6 MB, 12–15 fps |

## Sanitization Checklist Before Committing

Before adding any screenshot or screen recording to this directory, verify that none of the following appear in frame:

- Real API keys, Bearer tokens, or private MCP endpoint URLs
- Phone numbers, email addresses, verification codes / OTPs, or personal chat messages
- Payment details, bank cards, or real home addresses

## Quick Capture Commands (via ADB)

```powershell
# Capture a screenshot from a connected Android device
adb exec-out screencap -p > docs/assets/screenshots/01-chat-overlay.png

# Record a short 15-second demo clip
adb shell screenrecord --time-limit 15 /sdcard/mobile-agent-demo.mp4
adb pull /sdcard/mobile-agent-demo.mp4 .
```
