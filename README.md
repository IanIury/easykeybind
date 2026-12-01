<div align="center">

<img src="src/main/resources/easykeybind.png" alt="Easy Keybind Logo" width="112" />

# Easy Keybind

**Resolve massive modpack keybind conflicts visually and intelligently — without ever breaking your gameplay flow.**

[![Minecraft](https://img.shields.io/badge/Minecraft-1.21.1-5D8731?style=for-the-badge&logo=minecraft&logoColor=white)](https://www.minecraft.net/)
[![NeoForge](https://img.shields.io/badge/NeoForge-21.1.267-E06C3A?style=for-the-badge)](https://neoforged.net/)
[![Kotlin for Forge](https://img.shields.io/badge/Kotlin_for_Forge-5.3.0%2B-7F52FF?style=for-the-badge&logo=kotlin&logoColor=white)](https://modrinth.com/mod/kotlin-for-forge)
[![Environment](https://img.shields.io/badge/Side-Client--Side%20Only-0EA5E9?style=for-the-badge)](#-requirements--installation)
[![Version](https://img.shields.io/badge/Version-1.1--SNAPSHOT-334155?style=for-the-badge)](#-compatibility--credits)

</div>

**Easy Keybind** (`easykeybind`) is a **100% client-side** NeoForge `1.21.1` mod built for large modpacks where dozens of mods fight over the same keys. Whenever a real keybind conflict happens in your current context, a smooth **Radial ("Pie") Menu** lets you trigger the exact action you want—even keeping movement active, preserving pre-held mouse actions, or preserving GUI scroll positions—while a **100% Full-Size Visual Keybind Manager** gives you full control over layouts, modifiers, and custom key chords.

<p align="center">
  <img src="images/radial-satellite.png" alt="Main Showcase with Modifier Chords Satellite" width="900" />
  <br />
  <em>Context-aware Radial Conflict Menu with the purple <strong>Modifier Chords Satellite</strong> (<code>Hold B + Key</code>), 3D keycap center hub, compact hovered action pill, Command Details panel, and Free Look / Remember Choice toggles.</em>
</p>

---

## ✨ Key Features & Highlights

### 1. Smart Context-Aware Radial Menu & Modifier Satellite
- **Context-Sensitive Detection:** Opens automatically **only when a real conflict exists in the current context**, strictly separating `IN_GAME` actions from `GUI` actions (such as JEI recipe lookups or container screens), and supporting exact modifier + base-key fallback matching.
- **Modifier Chords Satellite (`Hold [Key] + Key`):** When a conflicted key is also bound as a Custom Key Chord modifier, a **purple Satellite Radial** opens alongside the main radial wheel—allowing instant chord execution while holding the trigger key, or mouse/scroll selection after releasing it.
- **GUI Scroll & Live Blurred Background Preservation:** When opened over an inventory or storage screen (like Chest, Creative Inventory or Applied Energistics 2 (AE2)), the background remains live and blurred while preserving your exact scroll position and cursor coordinates, dispatching GUI actions cleanly after the screen refreshes.
- **Rich Visual Feedback:** Displays authentic mod icons, centered 2-line wrapped command names, a 3D physical keycap or dynamic vector mouse icon in the center hub, a compact top hover pill, and a left **Command Details** panel showing mod, category, original default key, mod description, and conflicting siblings.
- **Zero-Interruption Movement & Held Actions:** Continue moving (`W, A, S, D`, jump, sneak, sprint) and keep pre-held mouse actions (such as aiming in **TaCZ**) active while the radial menu is open.

![Radial Menu](images/radial-menu.png)

---

### 2. Free Look & Remember Choice Modes
- **Free Look Mode (`Free Look: ON / OFF`):** Keeps your camera unlocked so you can keep looking around freely during combat or PvP, syncing an amber/orange accent across the center hub, top pill, and Command Details border. Navigate slices with the **Mouse Scroll Wheel** and confirm with **Middle-Click** (or hold & release the trigger key).
- **Remember Choice Mode (`Remember Choice: ON / OFF`):** Remembers your last chosen slice per key and pre-selects it automatically on the next open—and enables **instant Double-Tap execution** by pressing the same key twice within `280 ms`.

![Radial Modes](images/radial-modes.png)

---

### 3. Radial Right-Click Context Menu
Right-clicking any slice inside the Radial Menu (or Satellite) opens a compact grouped quick-action menu without leaving your world:
- **Set as Exclusive:** Unbinds all other conflicting actions on that key so only your chosen action remains bound.
- **Quick Rebind:** Suggests the best free key or modifier combination automatically.
- **Change Key (Keyboard):** Opens an inline full-size virtual keyboard right next to the radial menu to rebind on the fly.
- **Restore Default Key / Unbind Key (`None`) / Unbind Chord:** Reset or clear the binding or chord in one click.
- **Ignore / Stop Ignoring & Ignored Triggers Manager:** Hide actions from triggering the radial or inspect/unignore any hidden bindings on that key.

![Context Menu](images/context-menu.png)

![Inline Rebind Keyboard](images/radial-keyboard.png)

---

### 4. Full-Size 100% Visual Keybind Manager & Custom Key Chords
- **100% Full-Size Layout + Mouse Block:** Displays a complete keyboard adapted to your physical layout alongside a dedicated **Mouse Block** (`LMB`, `RMB`, `MMB`, `M4`, `M5`, plus dynamic `M6–M8`), cleanly responsive across every `GUI Scale` (`1x` to `4x`).
- **Smart Color Coding & Quick Filters:** Filter instantly with `All`, `Conflicts`, `Chords`, and `Ignored` pills alongside clear visual status badges (**Free**, **In Use**, **Conflict**, and purple **Modifier** / dual-color rendering).
- **Advanced Modifier & Custom Key Chord Support:** Differentiates left and right modifiers (`Shift`/`R-Shift`, `Ctrl`/`R-Ctrl`, `Alt`/`R-Alt`, including ABNT2 `AltGr` handling) and lets you bind **any key as a custom modifier** (*Custom Key Chords*, such as `B + R` or `M + G`).
- **Batch Modifier Transfer & Fast Organization:** Real-time search bar, detailed side inspector + conflict overview list, **Drag & Drop** to move bindings, **`Shift + Drag`** to swap bindings, right-click **`Move All Binds To...`** / **`Swap Binds With...`** across modifier tabs or modifier keys, and a 2-click safety **Reset Mod** button.

![Keybind Manager](images/keybind-manager.png)

![Keybind Manager Overview](images/keybind-manager-overview.png)

---

### 5. Zero-Config Smart Auto-Ignore
- Works out of the box on heavily modded instances by automatically ignoring essential Vanilla bindings (movement, attack, use, inventory, hotbar slots, toolbar activators) and mod bindings mapped to those base Vanilla keys so normal controls never open accidental popups.
- Need to see *everything* on a key anyway? Hold `[Mod Shortcut] + [Key]` (default **`/ + [Key]`**) at any time to force-inspect all bound actions—including `[Ignored]` triggers—and manage them directly.

---

## 🎮 Controls & Default Shortcuts

| Action / Context | Input / Shortcut | Behavior |
| :--- | :--- | :--- |
| **Open Keybind Manager** | `/` *(Tap — customizable in Controls)* | Opens the Full-Size Visual Keybind Manager (participates in conflict detection if `/` is shared). |
| **Force-Inspect Any Key** | Hold `R-ALT` + `/` + `[Key]` or `[Mouse Button]` | Forces the Radial Menu open showing **all** bindings on that key, including `[Ignored]` triggers. |
| **Select Radial Slice** | `Left-Click` | Executes the selected action in complete 1:1 isolation. |
| **Double-Tap Quick Run** | Press trigger key twice (`≤ 280 ms`) | With **Remember Choice: ON**, skips selection and immediately runs the remembered action. |
| **Free Look Navigation** | `Mouse Scroll` + `Middle-Click` | With **Free Look: ON**, rotates selection while keeping camera look unlocked; `Middle-Click` confirms. |
| **Radial Slice Options** | `Right-Click` on a slice | Opens Set Exclusive, Quick Rebind, Change Key, Restore Default, Unbind, and Ignore options. |
| **Move Keybindings** | `Drag & Drop` in Keybind Manager | Moves bindings from one key/mouse button to another (respecting the active modifier tab). |
| **Swap Keybindings** | `Shift + Drag` in Keybind Manager | Swaps all bindings between the source and target key/mouse button. |
| **Key / Chord Options** | `Right-Click` key in Keybind Manager | Set any key as a Custom Chord Modifier (`Key + ...`), restore defaults, or unbind all. |

---

## 📦 Requirements & Installation

**Easy Keybind is 100% Client-Side** (`displayTest = "IGNORE_ALL_VERSION"`). You do **not** need to install it on dedicated servers—it works seamlessly on vanilla and modded servers alike.

### Requirements
- **Minecraft:** `1.21.1`
- **Mod Loader:** **NeoForge** `21.1.267` or newer (`[21,)`)
- **Required Dependency:** [**Kotlin for Forge**](https://modrinth.com/mod/kotlin-for-forge) `5.3.0` or newer (`[5.3,)`)

### Installation
1. Install **NeoForge** for Minecraft `1.21.1`.
2. Download **Kotlin for Forge** (`5.3.0+`) and place it in your `.minecraft/mods/` folder.
3. Place the **Easy Keybind** `.jar` file in your `.minecraft/mods/` folder.
4. Launch the game—no configuration required! Press `/` anytime to open the Visual Keybind Manager.

---

## 🧩 Compatibility & Credits

- **Inventory & Recipe GUIs:** Built-in frame-synchronized GUI key dispatch and scroll/state preservation ensure full compatibility with **Just Enough Items (JEI)**, **EMI**, **REI**, **Applied Energistics 2 (AE2)**, and vanilla/modded container screens.
- **Event-Driven & Custom-Context Mods:** Full support for NeoForge `InputEvent`, `KeyConflictContext`, and `KeyModifier` isolation with mods such as **Timeless and Classics Zero (TaCZ)**, **Create**, **Iris Shaders**, **Immersive Aircraft**, and **Iron's Spells 'n Spellbooks**.
- **Mod Details:**
  - **Mod Name:** Easy Keybind
  - **Mod ID:** `easykeybind`
  - **Version:** `1.1-SNAPSHOT`
  - **Changelog:** [CHANGELOG.md](CHANGELOG.md)
  - **Author:** `IanIury13`
  - **License:** [MIT License](LICENSE)

---

### 🤖 Development Note
This project was designed and developed with **AI assistance**.

