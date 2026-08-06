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
screen, laid out for a phone held in landscape: a cluster of round buttons
under each thumb in the bottom corners, nothing crossing the middle of the
screen, and everything rarer behind a drawer. The same reference is available
in-game: open the drawer with **⋯** and tap **Help**.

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

### Thumb clusters

On screen during a mission, hidden while a menu is up. **▾** / **▴** in the
left corner collapses and restores both clusters, and the choice is remembered
between sessions. The buttons nearest each corner are the ones you press most.

**Right thumb — act:**

| Button | Action |
| --- | --- |
| `Tap` | Click at the cursor |
| `Move` | Movement disk for the selection |
| `Atk` | Latches force-attack: `Tap` and drags attack instead of selecting |
| `⋯` | Opens the drawer |

**Left thumb — look:**

| Button | Action |
| --- | --- |
| `Sens` | Sensors manager |
| `Bld` | Build manager |
| `Focus` | Focus the camera on the selection |
| `⇧` | Latches Shift on (add to selection); tap again to release |

### Drawer

Everything else Homeworld binds to a key, in a card that rises from **⋯**. It
shuts by itself after a one-shot order and stays open for the commands you
repeat (formation, tactics, prev/next, groups). Tap anywhere outside it to
close it.

| Row | Commands |
| --- | --- |
| Orders | Dock, Harvest, Special, Cancel (undo the last order), Kamikaze, Scuttle |
| Fleet | Research, Launch, Formation, Tactic ‹ / ›, tactical Overlay, RMB, Menu |
| Select | Mothership, All visible, Prev, Next, Deselect |
| Groups | 1–5: tap recalls a group, hold assigns the current selection to it |

Kamikaze and Scuttle are irreversible, so they need a deliberate hold — a tap
only reminds you.
