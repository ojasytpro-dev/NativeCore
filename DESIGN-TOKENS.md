# NativeCore design tokens

`src/design-tokens.css` defines the shared palette and the live Dark, Darker/OLED, and Light overrides. CSS and Tailwind share the same `--color-*` roles.

- Use workspace for the outer frame, island for tool windows, editor or console for content, and raised for selected tabs and controls.
- Use ink for primary text, secondary or meta for paths and telemetry, and the semantic success, warning, danger, and info roles for actual states.
- Use `--accent-primary` for selection, keyboard focus, and primary actions. Settings resolves the accent for the active theme.
- Use the Inter UI stack and the JetBrains Mono code stack. The base UI size is 13px.
- Use the layout gap, control radius, and elevation roles for common surfaces. Motion uses the 120, 200, and 320 ms tokens and honors reduced-motion preferences.
- Monaco and xterm resolve theme colors at runtime. When adding a role, check it in all three themes and test text contrast on the intended surface.
