# UX Requirements: Controller Aim Assist & Steam Controller Trackpad Overhaul

> **Repository:** Controlify fork (`lts/steam-controller-v2`) — applies automatically to both single-player and split-screen (Tandem Craft).

---

## 1. Optional Controller Aim Assist (Fair, Non-Annoying, PvE-First)

### Goals & Non-Goals
- **Goal:** Make aiming with a controller thumbstick comfortable and reliable during PvE combat (similar in feel to Call of Duty's aim assist), while staying completely out of the way during building, mining, farming, and exploring.
- **Non-Goals:**
  - **No aimlock / hard snapping** onto targets.
  - **No bullet bending / projectile magnetism / hitbox expansion.**
  - **No pulling onto distant targets** (e.g., mobs 100–200 blocks away).
  - **Not enabled by default** (strictly opt-in).

### Core Feel Requirements
1. **Aim Slowdown ("Sticky Friction"):**
   - Smoothly lowers look sensitivity when the crosshair moves into a soft bubble around a valid target to prevent overshooting fast or small mobs.
   - **Velocity-scaled escape:** Slowdown is strongest during fine adjustments and fades out when pushing the stick hard to turn away, so the camera never feels stuck or muddy.
   - **FOV-aware bubble:** Tightens proportionally when zooming in (bow draw, spyglass) so zoomed aiming stays crisp.
2. **Subtle Rotational Tracking (CoD-Style):**
   - Lightly nudges the camera to help track strafing/rushing mobs, capped well below 100% so the player still actively aims and finishes the fight.
   - **Active-Input Gate:** Never moves the camera while the player is idle (no auto-turret behavior); activates only while actively moving (left stick) or aiming (right stick).
   - **Yield on manual override:** Immediately yields when the player pushes the stick away from the target.
3. **Fairness & Anti-Annoyance Guarantees:**
   - **Strict line-of-sight:** Never activates through walls, terrain, or solid blocks.
   - **Target loyalty:** While engaged with one target, another mob crossing in the background must not yank the crosshair away.
   - **Thumbstick-focused by default:** Applies to stick aiming by default (gyro and trackpad already offer mouse-like precision; optional toggle if desired).
   - **Server Policy support:** Servers can disable aim assist (or PvP player targeting) via Controlify's server policy mechanism.

### Smart Context & Target Filtering
- **When Active (Default: `Weapons & Self-Defense`):**
  - Active when holding a weapon (swords, axes, bows, crossbows, tridents, maces, modded weapons).
  - **Self-Defense Window (~4 seconds):** Automatically wakes up briefly after taking mob damage even if holding blocks, a pickaxe, food, or an empty hand—so the player can defend themselves during an ambush.
  - Completely inactive while building, mining, or placing blocks peacefully.
  - Additional selectable modes: `Weapons Only`, `Ranged Aiming Only`, `Always`.
- **Target Filter (Default: `Hostiles Only`):**
  - **`Hostiles Only` (Default):** Hostile monsters plus currently angered neutral mobs (angry Endermen, Zombified Piglins, Wolves, etc.). Ignores passive animals, villagers, pets, and players.
  - **`All Mobs (PvE)`:** Includes passive/neutral mobs (e.g., hunting with a bow).
  - **`All incl. Players (PvP + PvE)`:** Explicitly opt-in, off by default, and subject to server policy.
- **Range Limits:**
  - **Melee / Close Defense:** Short combat range (~5–6 blocks default).
  - **Ranged Aiming (Bow / Crossbow / Trident):** Medium combat range (~24–32 blocks default).

### Settings UX
- **Top-Level Preset Selector** (covers most players without needing sliders):
  - `Off` *(default)*
  - `Precision` *(slowdown friction only, no rotational tracking)*
  - `Standard (Recommended)` *(CoD-style slowdown + gentle rotational tracking, Hostiles Only, Weapons & Self-Defense)*
  - `Strong` *(stronger PvE comfort / accessibility)*
  - `Custom` *(exposes fine-tuning options)*
- **Custom Fine-Tuning Options:**
  - Target Filter (`Hostiles Only` / `All Mobs` / `All incl. Players`)
  - When Active (`Weapons & Self-Defense` / `Weapons Only` / `Ranged Aiming Only` / `Always`)
  - Slowdown Strength & Tracking Assist Strength sliders
  - Max Melee Range & Max Ranged Range sliders
  - Apply to Gyro / Trackpad toggle (`Off` by default)

---

## 2. Steam Controller (2nd Gen) Trackpad UX Overhaul

### Goals & Constraints
- **Goal:** Make the Steam Controller trackpads feel native, comfortable, and precise in both menus (virtual cursor) and in-world camera control, following Valve's Steam Input guidelines.
- **Constraint:** For camera trackball mode, stay faithful to how a real physical trackball behaves per Steam's recommendations—do **not** over-engineer or add gimmicky behavior beyond authentic trackball feel.

### Virtual Cursor (Inventory & Menus) Requirements
1. **Calmer Sensitivity & Low-Speed Precision:**
   - Lower default cursor sensitivity so small thumb movements aren't overly twitchy.
   - Add a **Precision Curve** (default on, with `Linear 1:1` option): slow, deliberate thumb motion scales down for easy accuracy on small inventory slots, while faster swipes still traverse the screen in one comfortable motion.
2. **Ergonomic Thumb-Arc Rotation Compensation:**
   - Account for the natural diagonal arc of a thumb swiping sideways (configurable angle, sensible default ~12° on Steam Controller, 0° on flat pads) so sideways swipes move straight horizontally across inventory rows.
3. **Anti-Click-Nudge Stabilization:**
   - Prevent the subtle cursor nudge that occurs when clicking the trackpad without intensely focusing on holding the thumb completely motionless (thumb-squish / press-travel drift).
   - Dampen / anchor minor cursor displacement during click press onset and release so clicks land cleanly on the intended target, while immediately allowing intentional click-and-drag gestures.
4. **Item-Slot-Only Gentle Snapping on Lift:**
   - When lifting the thumb off the trackpad **while over an inventory item slot**, gently settle the cursor to the center of that item slot.
   - **No snapping outside item slots:** When over mod menus, sorting buttons, tabs, JEI/REI panels, or empty space, the cursor must stay strictly where placed with zero snapping.
   - Configurable toggle (default `On`).

### Camera Look (In-World) Requirements — Authentic Trackball Mode
1. **Physical Trackball Emulation (Steam Recommended):**
   - **Flick & Glide:** Quickly swiping and lifting the thumb carries release velocity into a smooth rolling glide that decelerates naturally via friction.
   - **Touch-to-Stop ("Catch the Ball"):** Touching the trackpad immediately brakes any ongoing spin so the player can flick-turn and stop dead-on a target.
   - **Friction Presets:** `Off` (direct mouse, stops immediately on lift), `Low`, `Medium` *(recommended default)*, `High`.
   - **Higher Vertical Friction:** Vertical spin slows down faster than horizontal spin so rapid horizontal flicks stay level with the horizon.
   - **Spin Haptics:** Subtle haptic ticks while the trackball is rolling, naturally spacing out as it decelerates.
2. **Ergonomic Rotation Angle & Vertical Scale:**
   - Apply the same thumb-arc rotation compensation so sideways sweeps track the horizon cleanly.
   - Lower vertical sensitivity relative to horizontal (~55% default, per Valve's 40–60% FPS guideline) to avoid accidental up/down wobble during horizontal turns.

### Trackpad Settings UX
- **Camera Look:**
  - Trackpad Camera Look (On/Off)
  - Trackball Mode (`Off` / `Low Friction` / `Medium Friction (Default)` / `High Friction`)
  - Camera Sensitivity & Camera Vertical Scale (~55% default)
- **Virtual Cursor:**
  - Trackpad Virtual Cursor (On/Off)
  - Cursor Sensitivity (calmer default)
  - Cursor Response (`Precision Curve (Default)` / `Linear 1:1`)
  - Click Stabilization / Anti-Nudge (On by default)
  - Snap to Item Slots on Lift (On by default — item slots only)
- **Shared Ergonomics & Feedback:**
  - Thumb Rotation Angle (slider, default ~12° on Steam Controller / 0° on flat pads)
  - Trackpad Scroll & Scroll Sensitivity
  - Haptic Feedback (swipe + trackball roll ticks)
