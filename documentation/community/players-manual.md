# Homeworld's Player Manual

## Demo

**📣 You can [play it now!][wasm demo] Right from your browser!**
(Will download ~70MiB of data. You need a good internet connection.)

[wasm demo]: https://gardens-of-kadesh.gitlab.io/gardens-of-kadesh/

## Full Game

Please read [the Installation Manual](./installation-manual.md).
You will need a copy of the original game, and might have to compile the source code yourself.

## Android (touch controls)

The Android build maps Homeworld's mouse-and-keyboard controls onto a touch
screen. The same reference is available in-game: open the command panel with
**⋯** and tap **Help**.

### Gestures

| Gesture | Action |
| --- | --- |
| One finger | Moves the cursor like a trackpad; a drag band-selects |
| Two fingers | Drag orbits the camera, pinch zooms. You can switch between the two without lifting your fingers, and a quick flick lets the view coast to a stop |
| Three fingers | Drag pans the viewpoint across space |
| Triple-tap | Focuses the camera on the current selection |
| Press and hold | Opens the order wheel where your thumb is — Move, Attack, Dock, Cancel, Harvest, Special — and points the cursor there, so the order lands on the spot you held. Needs ships selected; tap outside to dismiss |

In menus and dialogs a single finger acts as a direct pointer instead: the
cursor jumps to where you touch, so menu items are tapped directly.

### Quick bar

Always on screen during a mission, hidden while a menu is up. **‹** / **›**
collapses and restores it, and the choice is remembered between sessions.

| Button | Action |
| --- | --- |
| `LMB` / `RMB` | Click at the cursor |
| `⇧` | Latches Shift on (add to selection); tap again to release |
| `Esc` | Game menu |
| `Sensors` | Sensors manager |
| `Move` | Movement disk for the selection |
| `Atk` | Latches force-attack: `LMB` and drags attack instead of selecting |
| `Focus` / `Build` | Focus on the selection / build manager |
| `⋯` | Opens the command panel |

### Command panel

Everything else Homeworld binds to a key. The panel folds away by itself after
a one-shot order and stays open for the commands you repeat (formation,
tactics, prev/next, groups).

| Row | Commands |
| --- | --- |
| Orders | Dock, Harvest, Special, Cancel (undo the last order), Kamikaze, Scuttle |
| Fleet | Research, Launch, Formation, Tactic ‹ / ›, tactical Overlay |
| Select | Mothership, All visible, Prev, Next, Deselect |
| Groups | 1–5: tap recalls a group, hold assigns the current selection to it |

Kamikaze and Scuttle are irreversible, so they need a deliberate hold — a tap
only reminds you.
