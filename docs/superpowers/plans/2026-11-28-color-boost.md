# Color Boost Implementation Plan

> **For agentic workers:** Run this single T-07 follow-up inline with test-driven development. This supplements, not replaces, the accepted implementation plan.

**Goal:** A selectable Color Boost Look produces and reopens an actual color-boosted page render.

**Architecture:** A versioned classical appearance recipe uses the existing shared renderer, image-budget admission and editor selection path. The card describes the effect rather than displaying another method's sample.

**Tech stack:** Existing Kotlin/JVM, Android Compose and kotlinx serialization. No dependency or schema changes.

**Spec:** [Color Boost design](../specs/2026-11-28-color-boost-design.md).

**Scope:** Task T-07, attempt COLOR-BOOST-01, public base `909219b`. Own the new core transform and recipe, the existing appearance and editor consumers, their tests and scoped documentation. Existing appearance behavior stays unchanged. No installation, signing, merge or publication.

**Review focus:** Check the RGB coefficient order, clipping before blend, neutral identity, protection and cancellation, and saved recipe identity with no hidden finishing. Keep representative-page quality and device verification separate from the host evidence.

## One vertical slice

- [ ] Add tests exercising `EditorLooks.select(..., "color-boost")` through serialization and the appearance engine, and requiring the new carousel card. Pin `(180, 100, 70) → (210, 90, 45)` at full strength, exact neutral output, and clipped boundaries. Observe the failure against the existing code.
- [ ] Implement `AppearanceRecipe.ColorBoostV1(strength)` and `ColorBoost.apply` using `AppearanceBuffers` and `StageBlend`; dispatch as `color_boost_v1` with a checked two-RGB-buffer allowance. Register the opt-in card and the method/metadata labels, preserve compatible finishing and update shared strength handling.
- [ ] Run the focused checks and affected strict-offline JVM suites, verify clean writers and unchanged unrelated inputs, review the candidate and commit. Record any unrun native/quality gates separately.
