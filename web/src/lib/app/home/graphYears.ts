/**
 * The years the heatmap can be switched between, newest first.
 *
 * [available] are the years the server counts mail in. [current] is always among them, or its tab
 * would be gone for good after switching away from a year that has no mail yet. So is [selected]: a
 * switcher that does not show what it is switched to reads as broken.
 */
export function graphYears(available: readonly number[], current: number, selected: number): number[] {
    return [...new Set([...available, current, selected])].sort((a, b) => b - a);
}
