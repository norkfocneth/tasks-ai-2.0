# TaskAI Design System (`DESIGN.md`)

A calm, minimalist, aurora-lit offline assistant interface in Glacier Pearl (Light) and Polar Night (Dark) palettes.

## Palette
- `--bg-top` / `--bg-mid` / `--bg-bot`: Glacier Pearl `#f3f8fe -> #edf4fd -> #f7f1fa`; Polar Night `#060913 -> #0b1020 -> #080b14`
- `--ink`: `#141926` (light) / `#f2f5fc` (dark)
- `--ink-muted`: `#525d75` (light) / `#9aa6c0` (dark)
- `--ink-soft`: `rgba(20, 25, 38, 0.72)` (light) / `rgba(242, 245, 252, 0.74)` (dark)
- `--accent`: `#07707c` (light) / `#7be4ec` (dark)
- `--accent-ink`: `#ffffff` (light) / `#071019` (dark)
- `--rose`: `#a63467` (light) / `#f2aacb` (dark)
- `--danger`: `#b4234a` (light) / `#ff7b9c` (dark)

## Typography
- Primary family: `Manrope` (`400`, `500-600`, `700-800`) bundled offline in `app/src/main/assets/ui/fonts/`.
- Display scale: `30px` greeting headline (`font-medium`), `22px` wordmark, `20px` card titles, `14px` body, `12px` metadata, `11px` dock/chip labels.

## Spatial & Material Principles
- **Open Living Orb**: The Home particle `ThinkingOrb` floats freely in open space with zero confining dome, border, or plastic sheen overlay.
- **Top Flowing Aurora + Opening Curtain**: Live WebGL2 / Canvas 2D aurora curtains sweep softly downward from the top edge on cold launch and drift gently across the upper sky.
- **Flat Glass Hierarchy**: Single-level translucent surfaces with crisp hairline borders and `backdrop-filter: blur(24px)`, avoiding nested sub-cards, chromatic neon box-shadows, or pinched SVG clip-paths.
- **Radius Tokens**: `28px` composer/dock capsules, `24px` cards/modals, `16px` interactive controls, `9999px` icon buttons and pills.
