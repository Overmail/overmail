/**
 * The colours an inbox can be marked with in one click. Anything else goes through the custom
 * swatch; the server takes any `#rrggbb`. Lower case, because that is how the server answers, so a
 * stored preset is recognised as one.
 */
export const INBOX_COLOR_PRESETS = [
    {id: "red", hex: "#ef4444"},
    {id: "orange", hex: "#f97316"},
    {id: "yellow", hex: "#eab308"},
    {id: "green", hex: "#22c55e"},
    {id: "teal", hex: "#14b8a6"},
    {id: "blue", hex: "#3b82f6"},
    {id: "violet", hex: "#8b5cf6"},
    {id: "pink", hex: "#ec4899"},
] as const;
