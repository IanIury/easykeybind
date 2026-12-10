<div align="center">

<img src="src/main/resources/easykeybind.png" alt="Easy Keybind Logo" width="112" />

# Easy Keybind

**Resolve massive modpack keybind conflicts visually and intelligently — without ever breaking your gameplay flow.**

[![Minecraft](https://img.shields.io/badge/Minecraft-1.21.1-5D8731?style=for-the-badge&logo=minecraft&logoColor=white)](https://www.minecraft.net/)
[![NeoForge](https://img.shields.io/badge/NeoForge-21.1.267-E06C3A?style=for-the-badge)](https://neoforged.net/)
[![Kotlin for Forge](https://img.shields.io/badge/Kotlin_for_Forge-5.3.0%2B-7F52FF?style=for-the-badge&logo=kotlin&logoColor=white)](https://modrinth.com/mod/kotlin-for-forge)
[![Environment](https://img.shields.io/badge/Side-Client--Side%20Only-0EA5E9?style=for-the-badge)](#-requirements--installation)
[![Version](https://img.shields.io/badge/Version-1.2-334155?style=for-the-badge)](#-compatibility--credits)
[![License](https://img.shields.io/badge/License-MIT-10B981?style=for-the-badge)](LICENSE)

</div>

**Easy Keybind** (`easykeybind`) is a **100% client-side** NeoForge `1.21.1` mod built for large modpacks where dozens of mods fight over the same keys. Whenever a real keybind conflict happens in your current context, a smooth **Radial ("Pie") Menu** lets you trigger the exact action you want—keeping movement and pre-held mod actions active, preserving GUI scroll positions, and filtering bindings dynamically with **Smart Visibility Rules**—while a **100% Full-Size Visual Keybind Manager** gives you total control over layouts, action groups, presets, themes, and custom key chords.

<p align="center">
  <img src="images/radial-satellite.png" alt="Main Showcase with Modifier Chords Satellite" width="900" />
  <br />
  <em>Context-aware Radial Conflict Menu with the purple <strong>Modifier Chords Satellite</strong> (<code>Hold B + Key</code>), 3D keycap center hub, compact hovered action pill, Command Details panel, and Free Look / Remember Choice toggles.</em>
</p>

---

## ✨ Key Features & Highlights

### 1. Smart Context-Aware Radial Menu, Action Groups & Modifier Satellite
- **Context-Sensitive Detection:** Opens automatically **only when a real conflict exists in the current context**, strictly separating `IN_GAME` actions from `GUI` actions (such as JEI/EMI/REI lookups or container screens), with exact modifier + base-key fallback matching.
- **Modifier Chords Satellite (`Hold [Key] + Key`):** When a conflicted key is also bound as a Custom Key Chord modifier, a **purple Satellite Radial** opens alongside the main radial wheel—allowing instant chord execution while holding the trigger key, or mouse/scroll selection after releasing it.
- **Action Groups & Layout Edit Mode (`Edit Layout: ON / OFF`):** Drag radial slices to reorder/swap positions, hold over a slice (`0.4s`) to bundle multiple actions into a sequential **Action Group**, or click any group to rename and customize execution order (`#1 -> #2 -> ...`). Also supports **Auto-Group Same Mod + Default Key**.
- **Center Hub Quick-Trigger for Ignored Binds:** Click the center keycap/mouse hub (or middle-click in Free Look / release the trigger key) in either the main radial or chord satellite to run eligible ignored actions (`ALWAYS_ON_PRESS` / `ON_CLOSE`), or toggle **`Ignored: Show / Hide`** to inspect ignored actions on the fly.
- **GUI Scroll & Live Blurred Background Preservation:** When opened over an inventory or storage screen (such as Chest, Creative Inventory, or Applied Energistics 2), the background stays live and blurred while preserving scroll offset and cursor coordinates.
- **Zero-Interruption Movement & Pre-Held Actions:** Continue moving (`W, A, S, D`, jump, sneak, sprint) and keep pre-held continuous actions (such as **TaCZ** aiming or **ParCool!** *Fast Run/Swim* on `Left Ctrl`) active without flickering while the radial is open.
- **OS Shortcut Hardening:** Never intercepts native OS shortcuts (`Win`/`Super`, `PrintScreen`, `Alt + Tab`, `Ctrl + Alt + Del`) and cleanly clears key states on window focus loss so keys never get stuck.

![Radial Menu](images/radial-menu.png)

---

### 2. Free Look & Remember Choice Modes
- **Free Look Mode (`Free Look: ON / OFF`):** Keeps your camera unlocked so you can keep looking around freely during combat or PvP, syncing an amber/orange accent across the center hub, top pill, and Command Details border. Navigate slices with the **Mouse Scroll Wheel** and confirm with **Middle-Click** (or hold & release the trigger key).
- **Remember Choice Mode (`Remember Choice: ON / OFF`):** Remembers your last chosen slice per trigger context and pre-selects it automatically on the next open—and enables **instant Double-Tap execution** by pressing the same key twice within `280 ms`.

![Radial Modes](images/radial-modes.png)

---

### 3. Radial Right-Click Context Menu & Inline Rebinding
Right-clicking any slice inside the Radial Menu (or Satellite) opens a compact grouped quick-action menu without leaving your world:
- **Set as Exclusive:** Unbinds all other conflicting actions on that key so only your chosen action remains bound.
- **Quick Rebind & Inline Virtual Keyboard (`Change Key`):** Suggests the best free key/modifier combo automatically, or opens an inline full-size virtual keyboard right beside the radial menu to rebind on the fly.
- **Action Group & Smart Rules Shortcuts:** Create/edit Action Groups or open **Smart Visibility Rules** directly for a slice, entire group, or individual group member.
- **Restore Default / Unbind (`None`) / Ignore Rules:** Reset or unbind actions/chords, choose per-action ignore timing (`ALWAYS_ON_PRESS`, `BEFORE_OPEN`, `ON_OPEN`, `ON_CLOSE`), and manage hidden triggers.

![Context Menu](images/context-menu.png)

![Inline Rebind Keyboard](images/radial-keyboard.png)

---

### 4. Smart Visibility Rules Engine
Show or hide bindings and Action Groups in the radial menu automatically based on live gameplay context:
- **Multi-Group `OR` / `AND` Logic:** Combine multiple Rule Groups (`OR`) scoped to `ANY`, `IN_GAME`, or `GUI`, each with multiple `ALLOW / REQUIRE` or `BLOCK / HIDE` conditions (`AND`).
- **7 Condition Categories:** Holding Item, Armor / **Curios** Equipped, Active Status Effects, Block Looking At / Standing On, Entity Target / Nearby, Screen / GUI (with Recent GUIs & Same-Mod GUI picker), and Player State.
- **Unified Tag & Registry Autocomplete:** Filter with `#vanilla`, `#modid`, `#tag:...`, `#interactable`, `#any`, `#empty`, or exact `namespace:id` targets, with a real-time **`VISIBLE / HIDDEN`** context preview badge.

---

### 5. Full-Size 100% Visual Keybind Manager, Presets & Native Entry Points
- **100% Full-Size Layout + Mouse Block:** Displays a complete physical keyboard alongside a dedicated **Mouse Block** (`LMB`, `RMB`, `MMB`, `M4`, `M5`, plus dynamic `M6–M8`), responsive across every `GUI Scale` (`1x` to `4x`).
- **Quick Filters, Search & Color Coding:** Filter instantly with `All`, `Conflicts`, `Chords`, and `Ignored` pills alongside clear visual status states (**Free**, **In Use**, **Conflict**, and purple **Modifier** / dual-color rendering), real-time search, and conflict overview.
- **Advanced Modifiers & Custom Key Chords:** Differentiates left and right modifiers (`Shift`/`R-Shift`, `Ctrl`/`R-Ctrl`, `Alt`/`R-Alt`, including ABNT2 `AltGr` handling) and lets you bind **any key as a custom modifier** (*Custom Key Chords*, such as `B + R` or `M + G`).
- **Drag & Drop + Batch Transfers:** **Drag & Drop** to move bindings, **`Shift + Drag`** to swap bindings, right-click **`Move All Binds To...`** / **`Swap Binds With...`** across modifier tabs or modifier keys, **Preview in Radial Menu**, and a 2-click safety **Reset Mod** button.
- **First-Run Preset Wizard & Shareable Presets:** Offers a clean **Recommended Preset** on your first conflict (separating `IN_GAME` vs `GUI` contexts cleanly) and supports exporting/importing complete JSON presets (bindings, chords, smart rules, action groups, and themes) in `config/easykeybind/presets/`.
- **Native Minecraft UI Shortcuts:** Open the Visual Keybind Manager via **`/`** (customizable), directly from **`Mods -> Easy Keybind -> Config`**, or via the compact icon button right next to **`Options -> Controls -> Key Binds...`**.

![Keybind Manager](images/keybind-manager.png)

![Keybind Manager Overview](images/keybind-manager-overview.png)

---

### 6. Themes, Live Appearance Editor & Custom PNG Templates
Customize the entire look of Easy Keybind with zero FPS drop and zero per-frame disk I/O:
- **6 Built-In Biome & Dimension Themes:** `Modern Dark`, `Cherry Grove`, `Ancient City (Sculk)`, `The End`, `Nether Crimson`, and `Vanilla Classic`.
- **Live Appearance Modal (`Appearance & Themes`):** Adjust panel & radial opacity (`15%–100%`), Accent and Background Tint colors (`#RRGGBB` with `Ctrl+A` / `C` / `V`), **Border Style** (`Thin`, `Medium`, `Glow`), **Particle Density** (`Off`, `Low (10)`, `Normal (20)`), Ring Pulse animation, **Reset Default**, and **Save as Custom Theme**—all reflected instantly in an interactive **Live Mini Radial Preview**.
- **Custom PNG Templates & Resource Packs:** Ready-to-edit PNG templates (`radial_overlay_template.png`, `center_frame_template.png`, `particle_template.png`, plus `theme_example.json`) are generated automatically in `config/easykeybind/themes/_template/`. Drop your own themes into `config/easykeybind/themes/<id>/` or load them via Resource Packs (`assets/easykeybind/themes/<id>/`).

![Appearance & Themes](images/appearance-themes.png)

---

### 7. Zero-Config Smart Auto-Ignore & Clean Config Layout
- Works out of the box on heavily modded instances by automatically ignoring essential Vanilla bindings (movement, attack, use, inventory, hotbar slots, toolbar activators) and mod bindings mapped to those base Vanilla keys so normal controls never open accidental popups.
- Hold `[Mod Shortcut] + [Key]` (default **`R-ALT + / + [Key]`**) at any time to force-inspect all bound actions—including `[Ignored]` triggers—and manage them directly.
- All configuration files, presets, and custom themes live cleanly in **`config/easykeybind/`**.

---

## 🎮 Controls & Default Shortcuts

| Action / Context | Input / Shortcut | Behavior |
| :--- | :--- | :--- |
| **Open Keybind Manager** | `/` *(Tap — customizable in Controls)* | Opens the Full-Size Visual Keybind Manager (also available in `Mods -> Config` and `Options -> Controls`). |
| **Force-Inspect Any Key** | Hold `R-ALT` + `/` + `[Key]` or `[Mouse Button]` | Forces the Radial Menu open showing **all** bindings on that key, including `[Ignored]` triggers. |
| **Select Radial Slice** | `Left-Click` | Executes the selected action (or Action Group) in complete 1:1 isolation. |
| **Trigger Ignored Binds** | `Left-Click` Center Hub *(or release key)* | Runs eligible ignored actions (`ALWAYS_ON_PRESS` / `ON_CLOSE`) directly from the radial center hub. |
| **Double-Tap Quick Run** | Press trigger key twice (`≤ 280 ms`) | With **Remember Choice: ON**, skips selection and immediately runs the remembered action. |
| **Free Look Navigation** | `Mouse Scroll` + `Middle-Click` | With **Free Look: ON**, rotates selection while keeping camera look unlocked; `Middle-Click` confirms. |
| **Edit Radial Layout** | Toggle `Edit Layout: ON` in Radial | Drag slices to swap positions, hold `0.4s` over a slice to group, or click a group to edit sequence. |
| **Radial Slice Options** | `Right-Click` on a slice | Opens Set Exclusive, Quick Rebind, Change Key, Edit Group, Smart Rules, Restore Default, Unbind, and Ignore options. |
| **Move / Swap Keybindings** | `Drag & Drop` / `Shift + Drag` in Manager | Moves or swaps bindings between keys/mouse buttons (respecting the active modifier tab). |
| **Key / Chord Options** | `Right-Click` key in Keybind Manager | Set any key as a Custom Chord Modifier (`Key + ...`), preview in radial, batch-ignore, restore defaults, or unbind all. |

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
4. Launch the game—press `/` anytime, open **Mods → Easy Keybind → Config**, or click the Easy Keybind icon next to **Options → Controls → Key Binds...**.

---

## 🧩 Compatibility & Credits

- **Inventory & Recipe GUIs:** Built-in frame-synchronized GUI key dispatch and scroll/state preservation ensure full compatibility with **Just Enough Items (JEI)**, **EMI**, **REI**, **Applied Energistics 2 (AE2)**, and vanilla/modded container screens.
- **Event-Driven, Equipment & Movement Mods:** Full support for NeoForge `InputEvent`, `KeyConflictContext`, and `KeyModifier` isolation plus soft compatibility with **Curios**, **Timeless and Classics Zero (TaCZ)**, **ParCool!**, **Create**, **Iris Shaders**, **Immersive Aircraft**, and **Iron's Spells 'n Spellbooks**.
- **Mod Details:**
  - **Mod Name:** Easy Keybind
  - **Mod ID:** `easykeybind`
  - **Version:** `1.2`
  - **Changelog:** [CHANGELOG.md](CHANGELOG.md)
  - **Author:** `IanIury13`
  - **License:** [MIT License](LICENSE)

---

### 🤖 Development Note
This project was designed and developed with **AI assistance**.
