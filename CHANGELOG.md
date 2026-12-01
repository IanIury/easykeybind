# Changelog

All notable changes to **Easy Keybind** are documented in this file.

## [1.1-SNAPSHOT] — 2026-12-01

<p align="center">
  <img src="images/radial-satellite.png" alt="Radial Menu with Modifier Chords Satellite" width="900" />
  <br />
  <em>Main Radial Menu alongside the purple Modifier Chords Satellite (<code>Hold B + Key</code>), updated center keycap hub, compact top action pill, and Command Details panel.</em>
</p>

### ✨ Added
- **Modifier Chords Satellite Radial (`Hold [Key] + Key`):** When a conflicted key is also used as a Custom Key Chord modifier, a purple satellite radial menu renders right next to the main radial wheel—complete with a connecting line, mod icons, compact 2-line wrapped labels strictly bounded within the purple ring, and `+ Key` badges.
- **Zero-Latency Radial Open with Held Chords:** Keys with 2 or more active conflicting bindings now open `RadialKeybindScreen` immediately on `GLFW_PRESS` even when custom chords are registered on that key. Keeping the trigger key held lets you immediately fire `Trigger + Key` chords, while releasing the trigger alone keeps the radial open. (Release deferral remains reserved strictly for keys with 1 solo action + chords.)
- **Batch Modifier Transfer (`Move All Binds To...` / `Swap Binds With...`):** Right-click any modifier key or modifier tab in the Visual Keybind Manager to batch-move or batch-swap all bindings associated with that modifier.
- **Manager Quick Filters & 2-Click Full Reset:** Added `All`, `Conflicts`, `Chords`, and `Ignored` quick filter pills in `VisualKeybindManagerScreen`, immediate `KeyMapping.resetMapping()` + cache rebuild after every edit/drag/swap, and a 2-click `Reset Mod` → `Confirm Reset?` (4s window) that restores all vanilla/mod keybinds and resets mod settings.

### 🎨 UI / UX Polish
- **Radial Menu Visual Overhaul:** Smoother anti-aliased annular sectors and outer drop shadow, 3D physical keycap center hub, compact centered top hover pill (`Icon + Full Name + Context/HOLD`), symmetric 2-line slice labels bounded to the ring thickness, and Free Look orange/amber border synchronization across the center hub, top pill, and `Command Details` panel.
- **Redesigned Context Menus (`RadialKeybindScreen` & `VisualKeybindManagerScreen`):** Compact dynamic widths, opaque dark cards (`0xF50B111E`) with layered drop shadows, stylized mini-keycap headers, logical divider-separated action groups, 2px hover accent bars, tone-based color hierarchy, and right-aligned mini-pills.

### 🐛 Fixed
- **Pre-Held Mouse Actions in `Free Look: OFF`:** Masked `MouseHandler.isMouseGrabbed()` and restored pre-held mouse button states (`RadialMouseHoldTracker` + `MouseHandlerMixin`) so hold-to-aim mod actions (e.g. **TaCZ** Aim) are no longer canceled when opening the radial in `Free Look: OFF`.
- **Reliable Mod Dispatch & Input Isolation:** Fixed intermittent missed inputs and `InputEvent.Key` leaks across both `Free Look: OFF` and `Free Look: ON` (including **TaCZ** and **Iron's Spells 'n Spellbooks**), guaranteed multi-tick pulse duration for `consumeClick()`/`isDown()` consumers, and preserved `isDown = true` on solo hold-modifiers that also have chords.
- **Left Native Modifiers (`Left Alt` / `Left Shift` / `Left Ctrl`):** Fixed left-side native `KeyModifier` combos failing to fire when solo bindings existed on the left modifier key.

---

## [1.0-SNAPSHOT] — 2026-11-28
- Initial release with context-aware Radial Conflict Menu, `Free Look` & `Remember Choice` modes, inline virtual keyboard rebinding, Full-Size 100% Visual Keybind Manager, Custom Key Chords, Right-Side Modifier separation, and Smart Auto-Ignore.
